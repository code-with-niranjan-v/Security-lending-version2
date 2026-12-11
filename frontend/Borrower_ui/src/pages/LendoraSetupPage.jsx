import { useState } from 'react'
import { request, setSessionToken } from '../api/client'
import { ApiState, Button, DetailGrid, Panel } from '../components/UI'
import { FormMessage, WorkPage } from '../components/Work'
import { useRemote } from '../hooks/useRemote'

export default function LendoraSetupPage({ phase }) {
  const query = useRemote(() => request.get('/lendora/agreement-offer'), [], { enabled: phase === 'offer' })
  const [busy, setBusy] = useState(false)
  const [submitted, setSubmitted] = useState(false)
  const [error, setError] = useState('')
  const offer = query.data

  async function accept() {
    setBusy(true)
    setError('')
    try {
      await request.post('/lendora/agreement-offer/accept')
      setSubmitted(true)
    } catch (failure) {
      setError(failure.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <WorkPage title="Lendora borrower setup"
      action={<Button variant="outline" onClick={() => setSessionToken('')}>Sign out</Button>}>
      {phase === 'signup' ? (
        <Panel title="Waiting for Lendora agreement">
          <p>After the lender connects your organization and sends the agreement, close the borrower API and UI windows and rerun start-lendora-borrower.cmd.</p>
        </Panel>
      ) : (
        <Panel title="Review lender agreement">
          <ApiState token={true} loading={query.loading} error={query.error} reload={query.reload}>
            {offer && <>
              <DetailGrid data={offer.terms} fields={['number', 'effectiveDate', 'expiryDate',
                'creditLimit', 'feeRate', 'rebateRate', 'coverageRatio', 'billingFrequency',
                'rebateSettlementFrequency', 'dayBasis', 'recallAllowed', 'marginHours', 'recallHours']} />
              {offer.terms.collateralRules?.length > 0 && (
                <ul aria-label="Collateral eligibility">
                  {offer.terms.collateralRules.map(rule => (
                    <li key={`${rule.assetType}:${rule.securityId ?? 'cash'}`}>
                      {rule.assetType} {rule.securityId ?? ''} · Haircut {rule.haircut}
                    </li>
                  ))}
                </ul>
              )}
              <FormMessage error={error} />
              {submitted || offer.submitted ? (
                <p role="status">Acceptance queued. When LendDesk shows the agreement as Active, restart the borrower with start-lendora-borrower.cmd.</p>
              ) : <Button busy={busy} onClick={accept}>Accept agreement</Button>}
            </>}
          </ApiState>
        </Panel>
      )}
    </WorkPage>
  )
}
