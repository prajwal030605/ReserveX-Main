import { ArrowRight } from 'lucide-react'
import { Link, useLocation, useParams } from 'react-router'
import { price, when } from '../api'
import { validId } from '../../reservation/api'
import { Badge, human, Records, short, StatusFilter } from '../Records'
import { Back, Refresh, Resource, Title } from '../Workspace'
import { Decision } from './Decision'
import { stamp } from './Operations'

type Transaction = { id: string, title: string, status: string, createdAt: string, bookingRef: string | null }
type Order = Transaction & { totalPaise: number }
type Detail = Order & { timeline: { at: string, action: string }[] }
type Payment = Transaction & {
  orderId: string, amountPaise: number, refundId: string | null, refundStatus: string | null,
  canReconcile: boolean, canRetry: boolean,
}

function Lookup({ payments, review, order = '' }: { payments?: boolean, review?: boolean, order?: string }) {
  return <>
    <label>Reference<input name="reference" type="search" maxLength={80} defaultValue={order}
      placeholder={payments ? 'Booking, order or payment' : 'Booking or order'} /></label>
    <StatusFilter initial={review ? 'REVIEW' : ''} options={payments ? ['REVIEW', 'PENDING', 'FAILED', 'SUCCEEDED']
      : ['HELD', 'CONFIRMED', 'RELEASED', 'EXPIRED', 'CANCELLED']} />
    <label>Created (IST)<input name="date" type="date" /></label>
  </>
}

function Summary({ item, paise }: { item: Transaction, paise: number }) {
  return <>
    <div>
      <h2>{item.title}</h2>
      <p>{item.bookingRef ? 'Booking ' + short(item.bookingRef) : 'No booking reference'} · {stamp(item.createdAt)}</p>
    </div>
    <strong>{price(paise)}</strong>
    <Badge status={item.status} />
  </>
}

function ActivityLink({ id }: { id: string }) {
  return <Link className="nav-link" to={'/admin/bookings/' + id}>View timeline <ArrowRight aria-hidden /></Link>
}

export function Bookings() {
  return <Records<Order> title="Bookings" path="/admin/bookings"
    description={<p>Look up a booking reference or order ID. This list includes unpaid holds.</p>}
    empty="Check the reference or try a different date." row={order => <div className="ops-row">
      <Summary item={order} paise={order.totalPaise} />
      <ActivityLink id={order.id} />
    </div>}>
    <Lookup />
  </Records>
}

export function BookingActivity() {
  const { id = '' } = useParams()
  return <>
    <Back to="/admin/bookings">All bookings</Back>
    <Title title="Booking timeline"><Refresh /></Title>
    {validId(id) ? <Resource<Detail> path={'/admin/bookings/' + id}>{order => <>
      <section className="panel ops-row">
        <Summary item={order} paise={order.totalPaise} />
        <Link className="nav-link" to="/admin/payments" state={{ order: id }}>Related payments <ArrowRight aria-hidden /></Link>
      </section>
      <ol className="panel ops-timeline" aria-label="Activity">
        {order.timeline.map((item, i) => <li key={i}>
          <strong>{human(item.action)}</strong>
          <time dateTime={item.at}>{when(item.at, 'Asia/Kolkata', { dateStyle: 'medium', timeStyle: 'medium' })} IST</time>
        </li>)}
      </ol>
    </>}</Resource> : <p role="alert">Booking unavailable</p>}
  </>
}

export function Payments() {
  const { state } = useLocation()
  const order = validId(state?.order ?? '') ? state.order : ''
  const review = Boolean(state?.review)
  return <Records<Payment> title="Payments" path="/admin/payments"
    initial={order ? 'reference=' + order : review ? 'status=REVIEW' : ''}
    description={<p>Choose <b>Needs review</b> to find eligible recovery actions. The simulator verifies every outcome.</p>}
    empty="No payments match these filters. Clear them to see all attempts."
    row={(payment, done) => <>
      <div className="ops-row">
        <Summary item={payment} paise={payment.amountPaise} />
        <ActivityLink id={payment.orderId} />
      </div>
      <div className="ops-recovery">
        <p>Payment {short(payment.id)}{payment.refundStatus && ' · Refund ' + human(payment.refundStatus)}</p>
        {payment.canReconcile && <Decision label="Reconcile" confirmation="Confirm reconciliation"
          target={payment.title + ' · Payment ' + short(payment.id)} path={'/admin/payments/' + payment.id + '/reconcile'}
          impact="Check the stored simulator result for this payment. A confirmed capture may issue tickets or require a refund."
          success="Reconciliation accepted. Refresh to check the result." done={done} />}
        {payment.canRetry && payment.refundId && <Decision label="Retry refund" confirmation="Confirm retry"
          target={payment.title + ' · ' + price(payment.amountPaise) + ' · Refund ' + short(payment.refundId)}
          path={'/admin/refunds/' + payment.refundId + '/retry'}
          impact="Check the previous simulator result and resume this full refund. Released seats stay free."
          success="Refund retry accepted. Refresh to check the result." done={done} />}
      </div>
    </>}>
    <Lookup payments review={review} order={order} />
  </Records>
}
