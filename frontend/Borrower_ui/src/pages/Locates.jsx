import { useRef, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { ArrowRight, Plus, RefreshCw, Search } from 'lucide-react'
import { ApiState, Button, DataTable, DetailGrid, EmptyState, Field, KpiStrip, Modal, PageHeading, Panel, StatusBadge } from '../components/UI'
import { FormMessage, LiveGate, ResourceBody, WorkPage } from '../components/Work'
import { useApp } from '../hooks/useApp'
import { useRemote } from '../hooks/useRemote'
import { loans } from '../api/loans'
import { locates } from '../api/locates'
import { securities } from '../api/securities'
import { newReference } from '../api/client'
import { stamp } from '../utils/format'

const lendoraIntegration = import.meta.env.VITE_LENDORA_LOCATE_INTEGRATION === 'true'


export function LocatesPage() {
  const { mode } = useApp()
  const query = useRemote(() => locates.list(), [], { enabled: mode === 'live' })
  const rows = query.data || []
  return (
    <WorkPage
      title="Locate Requests"
      subtitle="Request confirmation that a lender can make an eligible security available. Approval does not reserve inventory and remains valid until used."
      stats={[
        { label: 'Locate requests', value: query.data?.length ?? '—', detail: 'Borrower-scoped records' },
        { label: 'Pending review', value: rows.filter(row => row.status === 'PENDING').length, detail: 'Custodian decision pending' },
        { label: 'Approved', value: rows.filter(row => row.status === 'APPROVED').length, detail: 'Available until used' },
        { label: 'Inventory hold', value: 'NO', detail: 'Reserved only after loan approval' },
      ]}
      action={<Link className="btn btn--primary" to="/locates/new"><Plus size={15} /> Request locate</Link>}
      guide={[
        'Choose an eligible MSLA, active security and positive whole quantity.',
        'Custodian reviews the request against current lender inventory.',
        'Approval confirms availability and does not reserve shares.',
        'Use an approved locate in one matching loan request.',
      ]}
      fix="Borrower locate request → Custodian review → loan request"
    >
      <LiveGate>
        <Panel title="My locate requests" actions={<Button variant="outline" icon={RefreshCw} onClick={query.reload}>Refresh</Button>}>
          <ApiState token={true} loading={query.loading} error={query.error} reload={query.reload}>
            <DataTable
              keyField="locateReference"
              rows={rows}
              emptyLabel="No locate requests have been submitted."
              columns={[
                { key: 'locateReference', label: 'Locate reference', render: value => <Link to={`/locates/${encodeURIComponent(value)}`}>{value}</Link> },
                { key: 'mslaReference', label: 'MSLA' },
                { key: 'securityIsin', label: 'Security' },
                { key: 'quantity', label: 'Requested' },
                { key: 'approvedQuantity', label: 'Approved' },
                { key: 'status', label: 'Status', render: value => <StatusBadge value={value} /> },
                { key: 'requestTime', label: 'Requested at', render: stamp },
                { key: 'expiryTime', label: 'Valid until', render: value => value ? stamp(value) : 'No expiry' },
              ]}
            />
          </ApiState>
        </Panel>
      </LiveGate>
    </WorkPage>
  )
}

export function NewLocatePage({ modal = false, onClose, onComplete } = {}) {
  const { mode, notify } = useApp()
  const navigate = useNavigate()
  const [searchParams] = useSearchParams()
  const mslaQuery = useRemote(() => loans.eligible(), [], { enabled: mode === 'live' })
  const securityQuery = useRemote(() => securities.active(), [], { enabled: mode === 'live' })
  const [form, setForm] = useState(() => ({ mslaReference: '', securityIsin: searchParams.get('isin') || '', quantity: '' }))
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const key = useRef(newReference('LOC'))
  const mslas = mslaQuery.data || []
  const selectedMsla = mslas.find(msla => msla.mslaReference === form.mslaReference)
  const securityRows = (securityQuery.data || []).filter(security =>
    security.status === 'ACTIVE'
      && (!selectedMsla?.allowedAssetTypes?.length
        || selectedMsla.allowedAssetTypes.includes(security.securityType)),
  )
  const update = (name, value) => setForm(current => ({ ...current, [name]: value }))

  async function submit(event) {
    event.preventDefault()
    setError('')
    const quantity = Number(form.quantity)
    if (!form.mslaReference || !securityRows.some(row => row.isin === form.securityIsin)
        || !Number.isSafeInteger(quantity) || quantity <= 0) {
      setError('Select an eligible MSLA, active security and positive whole quantity.')
      return
    }
    setBusy(true)
    try {
      const result = await locates.submit(
        { mslaReference: form.mslaReference, securityIsin: form.securityIsin, quantity },
        key.current,
      )
      key.current = newReference('LOC')
      notify(`Locate request submitted: ${result.locateReference}`, 'success')
      if (onComplete) onComplete(result)
      else navigate(`/locates/${encodeURIComponent(result.locateReference)}`)
    } catch (submitError) {
      setError(submitError.message)
    } finally {
      setBusy(false)
    }
  }

  const formContent = (
    <LiveGate>
      <Panel title="Locate details" subtitle="The Custodian operator reviews and decides asynchronously.">
        <ResourceBody query={mslaQuery}>
          {mslas.length === 0 ? (
            <EmptyState title="No eligible MSLA" text="Create or activate an MSLA with your Custodian before requesting a locate." />
          ) : (
            <form className="resource-form" onSubmit={submit}>
              <div className="form-grid">
                <Field
                  name="mslaReference"
                  label="Eligible MSLA"
                  required
                  value={form.mslaReference}
                  onChange={value => setForm(current => ({ ...current, mslaReference: value, securityIsin: '' }))}
                  options={mslas.map(msla => ({ value: msla.mslaReference, label: `${msla.mslaReference} · ${msla.baseCurrency} · ${msla.lenderOrganizationReference}` }))}
                />
                <Field
                  name="securityIsin"
                  label="Eligible security"
                  required
                  value={form.securityIsin}
                  onChange={value => update('securityIsin', value)}
                  options={securityRows.map(security => ({ value: security.isin, label: `${security.symbol || security.securityName} · ${security.isin} · ${security.currency}` }))}
                />
                <Field
                  name="quantity"
                  label="Requested quantity"
                  type="number"
                  min="1"
                  step="1"
                  required
                  value={form.quantity}
                  onChange={value => update('quantity', value)}
                  hint="Whole shares; the Custodian may approve a smaller amount."
                />
              </div>
              <FormMessage error={error} />
              <div className="form-actions">
                <Button type="submit" icon={ArrowRight} busy={busy} disabled={busy || mslaQuery.loading || securityQuery.loading || !securityRows.length}>Submit locate request</Button>
                {modal
                  ? <Button type="button" variant="outline" onClick={onClose}>Cancel</Button>
                  : <Link className="btn btn--outline" to="/locates">Cancel</Link>}
              </div>
            </form>
          )}
        </ResourceBody>
      </Panel>
    </LiveGate>
  )

  if (modal) return <Modal title="Request a Locate" subtitle="Ask the Custodian to confirm current availability before submitting a matching loan request." onClose={onClose}>{formContent}</Modal>

  return (
    <WorkPage
      title="Request a Locate"
      subtitle="Ask the Custodian to confirm current availability before submitting a matching loan request. Approval has no expiry."
      guide={[
        'The selected MSLA must belong to this Borrower and be active.',
        'Custodian validates the security against the MSLA and current lender inventory.',
        'Approval does not expire and does not reserve inventory.',
        'A later loan approval performs the authoritative inventory reservation.',
      ]}
      fix="Locate requests are separate from loan approval and settlement"
      footer="A locate is an availability confirmation only. Inventory can change before the loan is approved."
    >
      {formContent}
    </WorkPage>
  )
}

function LendoraReturnsPanel({ reference, refreshLoan }) {
  const query = useRemote(() => locates.lendoraReturns(reference), [reference])
  const [quantity, setQuantity] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const key = useRef(null)
  const balance = query.data
  const available = balance ? balance.outstandingQuantity - balance.pendingQuantity : 0

  function refresh() {
    query.reload()
    refreshLoan()
  }

  async function submit(event) {
    event.preventDefault()
    setError('')
    setBusy(true)
    try {
      key.current ??= newReference('RET')
      await locates.submitLendoraReturn(reference, Number(quantity), key.current)
      key.current = null
      setQuantity('')
      refresh()
    } catch (failure) {
      setError(failure.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <Panel title="Securities returns" actions={<Button variant="outline" icon={RefreshCw} onClick={refresh}>Refresh</Button>}>
      <ApiState token={true} loading={query.loading} error={query.error} reload={refresh}>
        {balance && <>
          <DetailGrid data={{ ...balance, availableQuantity: available, loanStatus: balance.outstandingQuantity === 0 ? 'CLOSED' : 'ACTIVE' }}
            fields={['loanStatus', 'outstandingQuantity', 'pendingQuantity', 'availableQuantity']} />
          {available > 0 && (
            <form className="resource-form" onSubmit={submit}>
              <Field name="returnQuantity" label="Shares to return" type="number" min={1} max={available}
                step={1} required value={quantity} onChange={event => setQuantity(event.target.value)} />
              <FormMessage error={error} />
              <Button type="submit" busy={busy}>Request return</Button>
            </form>
          )}
          <DataTable keyField="returnId" rows={balance.entries} emptyLabel="No returns have been requested."
            columns={[
              { key: 'returnId', label: 'Return ID' },
              { key: 'quantity', label: 'Quantity' },
              { key: 'status', label: 'Status', render: value => <StatusBadge value={value} /> },
              { key: 'decisionReference', label: 'Settlement reference or rejection reason' },
              { key: 'requestedAt', label: 'Requested at', render: stamp },
            ]} />
        </>}
      </ApiState>
    </Panel>
  )
}

function LendoraLoanPanel({ reference, reservation }) {
  const query = useRemote(() => locates.lendoraLoan(reference), [reference])
  const [quantity, setQuantity] = useState(String(reservation.approvedQuantity ?? ''))
  const [cashCollateral, setCashCollateral] = useState('')
  const [maturity, setMaturity] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function submit(event) {
    event.preventDefault()
    setError('')
    setBusy(true)
    try {
      await locates.submitLendoraLoan(reference, {
        quantity: Number(quantity),
        cashCollateral,
        maturityAt: maturity ? new Date(maturity).toISOString() : null,
      })
      query.reload()
    } catch (failure) {
      setError(failure.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <Panel title="Lendora loan" actions={<Button variant="outline" icon={RefreshCw} onClick={query.reload}>Refresh</Button>}>
        <ApiState token={true} loading={query.loading} error={query.error} reload={query.reload}>
          {query.data ? (
            <DetailGrid data={query.data} fields={['loanId', 'status', 'quantity', 'cashCollateral',
              'collateralStatus', 'releasedCash', 'maturityAt', 'reason', 'collateralReason']} />
          ) : reservation.status === 'ACTIVE' ? (
            <form className="resource-form" onSubmit={submit}>
              <div className="form-grid">
                <Field name="loanQuantity" label="Loan quantity" type="number" min={1} max={reservation.approvedQuantity}
                  step={1} required value={quantity} onChange={event => setQuantity(event.target.value)} />
                <Field name="loanCashCollateral" label="Cash collateral" type="number" min="0.000001" step="0.000001"
                  required value={cashCollateral} onChange={event => setCashCollateral(event.target.value)} />
                <Field name="loanMaturity" label="Maturity (local time)" type="datetime-local" value={maturity}
                  onChange={event => setMaturity(event.target.value)} />
              </div>
              <p className="info-banner">LendDesk confirms receipt of the cash collateral before settlement.</p>
              <FormMessage error={error} />
              <Button type="submit" busy={busy}>Submit loan request</Button>
            </form>
          ) : <p>An active reservation is required to submit a loan.</p>}
        </ApiState>
      </Panel>
      {query.data?.status === 'SETTLED' && <LendoraReturnsPanel reference={reference} refreshLoan={query.reload} />}
    </>
  )
}

function LendoraReservationPanel({ locate, expired }) {
  const { locateReference, approvedQuantity, expiryTime } = locate
  const query = useRemote(() => locates.reservation(locateReference), [locateReference])
  const [quantity, setQuantity] = useState(String(approvedQuantity ?? ''))
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const canReserve = expiryTime && !expired

  async function submit(event) {
    event.preventDefault()
    setError('')
    setBusy(true)
    try {
      await locates.reserve(locateReference, Number(quantity))
      query.reload()
    } catch (failure) {
      setError(failure.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <Panel title="Lendora reservation" actions={<Button variant="outline" icon={RefreshCw} onClick={query.reload}>Refresh</Button>}>
        <ApiState token={true} loading={query.loading} error={query.error} reload={query.reload}>
          {query.data ? (
            <DetailGrid data={query.data} fields={['reservationId', 'status', 'requestedQuantity', 'approvedQuantity', 'expiresAt', 'reason']} />
          ) : canReserve ? (
            <form className="resource-form" onSubmit={submit}>
              <Field name="reservationQuantity" label="Quantity to reserve" type="number" min={1} max={approvedQuantity} step={1}
                required value={quantity} onChange={event => setQuantity(event.target.value)} />
              <FormMessage error={error} />
              <Button type="submit" busy={busy}>Request reservation</Button>
            </form>
          ) : <p>The locate has expired.</p>}
        </ApiState>
      </Panel>
      {query.data && query.data.approvedQuantity != null &&
        <LendoraLoanPanel reference={locateReference} reservation={query.data} />}
    </>
  )
}

export function LocateDetailPage() {
  const { reference } = useParams()
  const { mode } = useApp()
  const query = useRemote(() => locates.get(reference), [reference], { enabled: mode === 'live' && !!reference })
  const row = query.data
  const expired = row?.status === 'APPROVED' && row.expiryTime && Date.parse(row.expiryTime) <= Date.now()
  const canBorrow = row?.status === 'APPROVED' && !expired
  return (
    <WorkPage
      title="Locate Details"
      subtitle="Review the Custodian decision and its validity before linking it to a loan request."
      action={<Link className="btn btn--outline" to="/locates"><ArrowRight size={15} /> All locates</Link>}
      stats={[
        { label: 'Reference', value: reference || '—', detail: 'Borrower-owned' },
        { label: 'Decision', value: expired ? 'EXPIRED' : row?.status || '—', detail: 'Custodian response' },
        { label: 'Approved quantity', value: row?.approvedQuantity ?? '—', detail: `Requested ${row?.quantity ?? '—'}` },
        { label: 'Valid until', value: row?.expiryTime ? stamp(row.expiryTime) : 'No expiry', detail: 'Remains available until used' },
      ]}
    >
      <LiveGate>
        <Panel title="Locate request status">
          <ApiState token={true} loading={query.loading} error={query.error} reload={query.reload}>
            {row && <>
              <DetailGrid data={row} fields={['locateReference', 'mslaReference', 'securityIsin', 'quantity', 'approvedQuantity', 'status', 'responseReason', 'submissionStatus', 'requestTime', 'respondedAt', 'expiryTime']} />
              {expired && <p className="info-banner" role="status">This locate has expired. Submit a new locate request before creating a loan request.</p>}
              {canBorrow && !lendoraIntegration && <Link className="btn btn--primary" to={`/requests/new?locateReference=${encodeURIComponent(row.locateReference)}`}>Create matching loan request <ArrowRight size={15} /></Link>}
            </>}
          </ApiState>
        </Panel>
        {lendoraIntegration && row?.status === 'APPROVED' &&
          <LendoraReservationPanel key={reference} locate={row} expired={expired} />}
      </LiveGate>
    </WorkPage>
  )
}
