import { createRoot } from 'react-dom/client'
import { BrowserRouter, Navigate, Route, Routes } from 'react-router'
import { Header } from './Header'
import { SeatsPage } from './reservation/SeatsPage'
import { Checkout } from './reservation/Checkout'
import { Payment } from './booking/Payment'
import { History, BookingDetail, Tickets } from './booking/Bookings'
import { Scanner } from './staff/Scanner'
import { Analytics } from './staff/Analytics'
import { Attendees } from './staff/Attendees'
import { Audit, Dashboard, Health, Shows, Users } from './staff/admin/Operations'
import { BookingActivity, Bookings, Payments } from './staff/admin/Transactions'
import { AccountPage } from './account/AccountPage'
import { AuthPage } from './account/AuthPage'
import { StatusPage } from './status/StatusPage'
import { Browse, EventPage } from './discovery/Discovery'
import { Workspace } from './staff/Workspace'
import { EventList, NewEvent, OrganizerDetail } from './staff/Organizer'
import { Schedule } from './staff/Schedule'
import { Venues } from './staff/Venues'
import { Queue, ReviewPage } from './staff/Review'
import './styles.css'
import './staff/staff.css'
import './staff/operations.css'
import './discovery/discovery.css'
import './reservation/reservation.css'
import './booking/booking.css'

createRoot(document.getElementById('root')!).render(
  <BrowserRouter>
    <Header />
    <Routes>
      <Route path="/" element={<Browse />} />
      <Route path="/events" element={<Browse />} />
      <Route path="/events/:id" element={<EventPage />} />
      <Route path="/shows/:id/seats" element={<SeatsPage />} />
      <Route path="/checkout/:id" element={<Checkout />} />
      <Route path="/checkout/:id/pay" element={<Payment />} />
      <Route path="/bookings" element={<History />} />
      <Route path="/bookings/:id" element={<BookingDetail />} />
      <Route path="/bookings/:id/confirmed" element={<BookingDetail confirmed />} />
      <Route path="/bookings/:id/tickets" element={<Tickets />} />
      <Route path="/status" element={<><title>System status · ReserveX</title><StatusPage /></>} />
      <Route path="/login" element={<AuthPage key="login" register={false} />} />
      <Route path="/register" element={<AuthPage key="register" register />} />
      <Route path="/account" element={<AccountPage />} />
      <Route path="/organizer" element={<Workspace role="ORGANIZER" />}>
        <Route index element={<EventList />} />
        <Route path="events/new" element={<NewEvent />} />
        <Route path="events/:id" element={<OrganizerDetail />} />
        <Route path="events/:id/shows" element={<Schedule />} />
        <Route path="shows/:id/scan" element={<Scanner />} />
        <Route path="shows/:id/analytics" element={<Analytics />} />
        <Route path="shows/:id/attendees" element={<Attendees />} />
        <Route path="venues" element={<Venues />} />
      </Route>
      <Route path="/admin" element={<Workspace role="ADMIN" />}>
        <Route index element={<Dashboard />} />
        <Route path="users" element={<Users />} />
        <Route path="shows" element={<Shows />} />
        <Route path="bookings" element={<Bookings />} />
        <Route path="bookings/:id" element={<BookingActivity />} />
        <Route path="payments" element={<Payments />} />
        <Route path="audit" element={<Audit />} />
        <Route path="health" element={<Health />} />
        <Route path="events" element={<Queue />} />
        <Route path="events/:id" element={<ReviewPage />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  </BrowserRouter>,
)
