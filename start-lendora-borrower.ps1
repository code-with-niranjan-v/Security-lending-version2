param(
    [Parameter(Position = 0)][string]$IntegrationConfig,
    [Parameter(Position = 1)][string]$LendoraRepository,
    [ValidateRange(10, 1800)][int]$StartupTimeoutSeconds = 240,
    [switch]$SignupOnly
)

$ErrorActionPreference = 'Stop'
$onboardingOnly = [bool]$SignupOnly
$offerPending = $false
if ($SignupOnly -and -not [string]::IsNullOrWhiteSpace($IntegrationConfig)) {
    throw 'Use -SignupOnly without a manual integration YAML.'
}
if ([string]::IsNullOrWhiteSpace($LendoraRepository)) {
    $LendoraRepository = Join-Path (Split-Path -Parent $PSScriptRoot) 'security-lending'
}
if (-not (Test-Path -LiteralPath $LendoraRepository -PathType Container)) {
    throw "Lendora checkout missing at $LendoraRepository. Place it beside this repo or pass its path with -LendoraRepository."
}
$lendora = (Resolve-Path -LiteralPath $LendoraRepository).Path
$adapter = Join-Path $lendora 'fix-adapter-service'
$profile = Join-Path $adapter 'src/main/resources/application-version2-locate.properties'
$probe = Join-Path $lendora 'scripts/CheckSplitKafka.java'
$libs = Join-Path $lendora 'kafka-ui-portal/kafka_2.13-4.4.0/libs'
foreach ($file in $profile, $probe, (Join-Path $libs 'kafka-clients-4.4.0.jar')) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        throw "Missing $file. On the borrower machine, update the security-lending checkout to integration/version2-borrower-fix. These files are included in that Git branch."
    }
}

if ([string]::IsNullOrWhiteSpace($IntegrationConfig)) {
    $settingsPath = Join-Path $PSScriptRoot 'config/lendora-borrower.psd1'
    if (-not (Test-Path -LiteralPath $settingsPath -PathType Leaf)) {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'config/lendora-borrower.example.psd1') -Destination $settingsPath
        Write-Host "Created $settingsPath with the default lender address."
    }
    $settings = Import-PowerShellDataFile -LiteralPath $settingsPath
    $lenderHost = $settings.LenderHost
    if ($lenderHost -notmatch '^[A-Za-z0-9][A-Za-z0-9.-]*$') {
        throw "Set LenderHost to the lender IP or hostname in $settingsPath."
    }
    $env:VERSION2_LENDER_DIRECTORY_HOST = $lenderHost
    $env:SERVER_FORWARD_HEADERS_STRATEGY = 'none'
    if (-not $onboardingOnly) {
        try {
            $mapping = Invoke-RestMethod -Uri "http://${lenderHost}:8084/internal/version2/locate-mapping" -TimeoutSec 10
        } catch {
            if ($_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 409) {
                $onboardingOnly = $true
                Write-Host 'Starting borrower signup. After connecting the borrower and activating its MSLA in LendDesk, stop the borrower API and UI and rerun this command.'
            } else {
                throw "Cannot load the integration mapping from ${lenderHost}:8084. Start the updated lender and check its logs, borrower host, and active MSLA. $($_.Exception.Message)"
            }
        }
    }
    if (-not $onboardingOnly) {
        $securities = @{}
        foreach ($entry in $mapping.securities.PSObject.Properties) {
            $row = $entry.Value
            $securities["[$($entry.Name)]"] = @{
                'lender-id' = $row.lenderId
                symbol = $row.symbol
                name = $row.name
                'asset-type' = $row.assetType
            }
        }
        $configData = @{app = @{'lendora-locate' = @{
            'lender-fix-host' = $lenderHost
            'borrower-fix-comp-id' = $mapping.borrowerFixCompId
            'borrower-reference' = $mapping.borrowerReference
            'organization-id' = $mapping.organizationId
            'lender-external-id' = $mapping.lenderExternalId
            'custodian-reference' = $mapping.lenderExternalId
            'msla-id' = $mapping.mslaId
            'msla-reference' = $mapping.mslaReference
            'effective-date' = $mapping.effectiveDate
            'expiry-date' = $mapping.expiryDate
            currency = $mapping.currency
            securities = $securities
        }}}
        if ($mapping.offeredAgreementId) {
            $offerPending = $true
            $configData.app['lendora-locate']['offer-id'] = $mapping.offeredAgreementId
            $configData.app['lendora-locate']['offer-terms-json'] = $mapping.offerTerms | ConvertTo-Json -Depth 12 -Compress
        }
        $IntegrationConfig = Join-Path $PSScriptRoot 'config/lendora-locate.generated.yml'
        [IO.File]::WriteAllText($IntegrationConfig, ($configData | ConvertTo-Json -Depth 10), [Text.UTF8Encoding]::new($false))
    }
}
if (-not $onboardingOnly) {
    $config = Get-Item -LiteralPath $IntegrationConfig
    if ($config.PSIsContainer -or $config.Extension -notin '.yml', '.yaml') {
        throw 'Provide a Version 2 integration YAML file.'
    }
}
$bootstrap = $env:KAFKA_BOOTSTRAP_SERVERS
if ([string]::IsNullOrWhiteSpace($bootstrap)) { $bootstrap = 'localhost:9092' }
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java.exe' }
$topics = @('sec-lending-requests', 'sec-lending-responses', 'sec-lending-responses.DLT',
    'borrower.commands.v1', 'borrower.commands.v1.DLT', 'borrower.confirmations.v1')
$clientJars = Get-ChildItem -LiteralPath $libs -File | Where-Object {
    $_.Name -match '^(kafka-clients|slf4j-api|slf4j-reload4j|log4j-slf4j-impl|log4j-api|log4j-core)-.*\.jar$'
}
$classpath = $clientJars.FullName -join [IO.Path]::PathSeparator
if (-not $onboardingOnly) {
    & $java -cp $classpath $probe $bootstrap 'false' @topics
    if ($LASTEXITCODE -ne 0) {
        throw "Borrower Kafka is not ready at $bootstrap. Start the borrower broker and create the integration topics."
    }
}

$ui = Join-Path $PSScriptRoot 'frontend/Borrower_ui'
$npm = (Get-Command npm.cmd -ErrorAction Stop).Source
if (-not (Test-Path -LiteralPath (Join-Path $ui 'node_modules') -PathType Container)) {
    Push-Location -LiteralPath $ui
    try {
        & $npm ci --no-audit --no-fund
        if ($LASTEXITCODE -ne 0) { throw 'Borrower UI dependency installation failed.' }
    } finally { Pop-Location }
}

function Start-ServiceWindow([string]$Name, [string]$Directory, [string]$Command) {
    Write-Host "Starting $Name..."
    Start-Process -FilePath $env:ComSpec -WorkingDirectory $Directory -WindowStyle Normal `
        -ArgumentList ('/d /k title "' + $Name + '" & ' + $Command)
}

function Wait-Ready([string]$Name, [scriptblock]$Check) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        try { if (& $Check) { return } } catch { }
        Start-Sleep -Seconds 2
    } while ($timer.Elapsed.TotalSeconds -lt $StartupTimeoutSeconds)
    throw "$Name did not become ready within $StartupTimeoutSeconds seconds. Check its service window."
}

$env:KAFKA_BOOTSTRAP_SERVERS = $bootstrap
$env:SPRING_KAFKA_BOOTSTRAP_SERVERS = $bootstrap
$custodianPort = if ($env:CUSTODIAN_PORT) { $env:CUSTODIAN_PORT } else { 8081 }
$env:CUSTODIAN_PORT = $custodianPort
if (-not $env:CUSTODIAN_SERVICE_BASE_URL) {
    $env:CUSTODIAN_SERVICE_BASE_URL = "http://127.0.0.1:$custodianPort"
}
# The FIX bridge owns the cross-system workflow on the borrower Kafka broker.
Start-ServiceWindow 'Version 2 Custodian' (Join-Path $PSScriptRoot 'backend/custodian_service') 'set "APP_MESSAGING_CONSUMER_ENABLED=false" & set "APP_MESSAGING_PUBLISHER_ENABLED=false" & call mvnw.cmd spring-boot:run'

if ($onboardingOnly) {
    $env:APP_LENDORA_LOCATE_ENABLED = 'false'
    $env:APP_MESSAGING_CONSUMER_ENABLED = 'false'
    $env:APP_MESSAGING_PUBLISHER_ENABLED = 'false'
} else {
    $env:SPRING_CONFIG_ADDITIONAL_LOCATION = $config.FullName
    Start-ServiceWindow 'Lendora FIX bridge' $adapter 'call mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=borrower,version2-locate'
    $env:APP_LENDORA_LOCATE_ENABLED = 'true'
}
$env:BORROWER_PORT = '8082'
Start-ServiceWindow 'Version 2 Borrower' (Join-Path $PSScriptRoot 'backend/borrower_service') 'call mvnw.cmd spring-boot:run'

$adapterPort = if ($env:VERSION2_FIX_HTTP_PORT) { $env:VERSION2_FIX_HTTP_PORT } else { 8183 }
Wait-Ready 'Version 2 Custodian API' {
    (Invoke-RestMethod -Uri "http://127.0.0.1:${custodianPort}/actuator/health" -TimeoutSec 4).status -eq 'UP'
}
Wait-Ready 'Version 2 Borrower API' {
    (Invoke-RestMethod -Uri 'http://127.0.0.1:8082/actuator/health' -TimeoutSec 4).status -eq 'UP'
}
if (-not $onboardingOnly) {
    Wait-Ready 'Lendora FIX session' {
        $status = Invoke-RestMethod -Uri "http://127.0.0.1:${adapterPort}/api/v1/adapter/status" -TimeoutSec 4
        $status.success -and [bool]($status.data.sessions | Where-Object {
            $_.loggedOn
        })
    }

    $env:VITE_LENDORA_LOCATE_INTEGRATION = 'true'
} else {
    $env:VITE_LENDORA_LOCATE_INTEGRATION = 'false'
}
$env:VITE_LENDORA_SETUP_PHASE = if ($onboardingOnly) { 'signup' } elseif ($offerPending) { 'offer' } else { '' }
Start-ServiceWindow 'Version 2 Borrower UI' $ui 'call npm.cmd run dev -- --host 127.0.0.1 --strictPort'
Wait-Ready 'Version 2 Borrower UI' {
    (Invoke-WebRequest -Uri 'http://127.0.0.1:5174/' -UseBasicParsing -TimeoutSec 4).StatusCode -eq 200
}
Write-Host 'Borrower UI: http://localhost:5174'
