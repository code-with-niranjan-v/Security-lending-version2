param(
    [Parameter(Mandatory = $true, Position = 0)][string]$IntegrationConfig,
    [Parameter(Mandatory = $true, Position = 1)][string]$LendoraRepository,
    [ValidateRange(10, 1800)][int]$StartupTimeoutSeconds = 240
)

$ErrorActionPreference = 'Stop'
$config = Get-Item -LiteralPath $IntegrationConfig
if ($config.PSIsContainer -or $config.Extension -notin '.yml', '.yaml') {
    throw 'Provide a Version 2 integration YAML file.'
}
$lendora = (Resolve-Path -LiteralPath $LendoraRepository).Path
$adapter = Join-Path $lendora 'fix-adapter-service'
$profile = Join-Path $adapter 'src/main/resources/application-version2-locate.properties'
$probe = Join-Path $lendora 'scripts/CheckSplitKafka.java'
$libs = Join-Path $lendora 'kafka-ui-portal/kafka_2.13-4.4.0/libs'
if (-not (Test-Path -LiteralPath $profile -PathType Leaf) -or
    -not (Test-Path -LiteralPath $probe -PathType Leaf) -or
    -not (Test-Path -LiteralPath $libs -PathType Container)) {
    throw 'Use the Lendora integration/version2-borrower-fix checkout with its bundled Kafka libraries.'
}
foreach ($name in 'LENDORA_FIX_HOST', 'LENDORA_LENDER_EXTERNAL_ID', 'VERSION2_FIX_ORGANIZATION_ID') {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Set $name before running the borrower launcher."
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
& $java -cp $classpath $probe $bootstrap 'false' @topics
if ($LASTEXITCODE -ne 0) {
    throw "Borrower Kafka is not ready at $bootstrap. Start the borrower broker and create the integration topics."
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
Start-ServiceWindow 'Lendora FIX bridge' $adapter 'call mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=borrower,version2-locate'
$env:SPRING_CONFIG_ADDITIONAL_LOCATION = $config.FullName
$env:APP_LENDORA_LOCATE_ENABLED = 'true'
$env:BORROWER_PORT = '8082'
Start-ServiceWindow 'Version 2 Borrower' (Join-Path $PSScriptRoot 'backend/borrower_service') 'call mvnw.cmd spring-boot:run'

$adapterPort = if ($env:VERSION2_FIX_HTTP_PORT) { $env:VERSION2_FIX_HTTP_PORT } else { 8183 }
Wait-Ready 'Version 2 Borrower API' {
    (Invoke-RestMethod -Uri 'http://127.0.0.1:8082/actuator/health' -TimeoutSec 4).status -eq 'UP'
}
Wait-Ready "FIX session with $($env:LENDORA_FIX_HOST)" {
    $status = Invoke-RestMethod -Uri "http://127.0.0.1:${adapterPort}/api/v1/adapter/status" -TimeoutSec 4
    $status.success -and [bool]($status.data.sessions | Where-Object {
        $_.counterpartyId -eq $env:LENDORA_LENDER_EXTERNAL_ID -and $_.loggedOn
    })
}

$env:VITE_LENDORA_LOCATE_INTEGRATION = 'true'
Start-ServiceWindow 'Version 2 Borrower UI' $ui 'call npm.cmd run dev -- --host 127.0.0.1 --strictPort'
Wait-Ready 'Version 2 Borrower UI' {
    (Invoke-WebRequest -Uri 'http://127.0.0.1:5174/' -UseBasicParsing -TimeoutSec 4).StatusCode -eq 200
}
Write-Host 'Borrower UI: http://localhost:5174'
