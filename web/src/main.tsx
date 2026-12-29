import { createRoot } from 'react-dom/client'
import { BrowserRouter, Navigate, Route, Routes } from 'react-router'
import { Header } from './Header'
import { AccountPage } from './account/AccountPage'
import { AuthPage } from './account/AuthPage'
import { StatusPage } from './status/StatusPage'
import './styles.css'

createRoot(document.getElementById('root')!).render(
  <BrowserRouter>
    <Header />
    <Routes>
      <Route path="/" element={<StatusPage />} />
      <Route path="/login" element={<AuthPage key="login" register={false} />} />
      <Route path="/register" element={<AuthPage key="register" register />} />
      <Route path="/account" element={<AccountPage />} />
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  </BrowserRouter>,
)
