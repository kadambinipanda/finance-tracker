import { lazy, Suspense, useState } from 'react';
import { Link, NavLink, Navigate, Outlet, Route, Routes, useNavigate } from 'react-router-dom';
import { Alert, Box, Button, Divider, Drawer, IconButton, LinearProgress, Paper, Stack, Typography } from '@mui/material';
import {
  AccountBalanceWalletOutlined, AddOutlined, AutorenewOutlined, BarChartOutlined, DashboardOutlined,
  FileUploadOutlined, FlagOutlined, LogoutOutlined, MenuOutlined, ReceiptLongOutlined, SavingsOutlined, SettingsOutlined,
} from '@mui/icons-material';
import { useRemote, useSession } from './api';
import { Field } from './ui';
const Dashboard = lazy(() => import('./pages/Dashboard').then((module) => ({ default: module.Dashboard })));
const Accounts = lazy(() => import('./pages/Accounts').then((module) => ({ default: module.Accounts })));
const Transactions = lazy(() => import('./pages/Transactions').then((module) => ({ default: module.Transactions })));
const Budgets = lazy(() => import('./pages/Budgets').then((module) => ({ default: module.Budgets })));
const Goals = lazy(() => import('./pages/Goals').then((module) => ({ default: module.Goals })));
const Portfolio = lazy(() => import('./pages/Portfolio').then((module) => ({ default: module.Portfolio })));
const PortfolioTax = lazy(() => import('./pages/PortfolioTax').then((module) => ({ default: module.PortfolioTax })));
const PortfolioReconciliation = lazy(() => import('./pages/PortfolioReconciliation').then((module) => ({ default: module.PortfolioReconciliation })));
const Imports = lazy(() => import('./pages/Imports').then((module) => ({ default: module.Imports })));
const BankStatements = lazy(() => import('./pages/BankStatements').then((module) => ({ default: module.BankStatements })));
const StatementRules = lazy(() => import('./pages/StatementRules').then((module) => ({ default: module.StatementRules })));
const Settings = lazy(() => import('./pages/Settings').then((module) => ({ default: module.Settings })));

const navigation = [
  ['/', 'Dashboard', DashboardOutlined],
  ['/accounts', 'Accounts', AccountBalanceWalletOutlined],
  ['/transactions', 'Transactions', ReceiptLongOutlined],
  ['/budgets', 'Budgets', SavingsOutlined],
  ['/goals', 'Goals', FlagOutlined],
  ['/portfolio', 'Portfolio', BarChartOutlined],
  ['/imports', 'Imports', FileUploadOutlined],
  ['/settings', 'Settings', SettingsOutlined],
];

function Brand() {
  return <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
    <Box className="brand-icon"><AccountBalanceWalletOutlined sx={{ fontSize: 21 }} /></Box>
    <Box><Typography className="brand-title">Finance Tracker</Typography></Box>
  </Stack>;
}

function SideNav({ onNavigate }) {
  const { session, signOut } = useSession();
  return <Box className="side-nav">
    <Link className="brand-link" to="/" onClick={onNavigate}><Brand /></Link>
    <Box component="nav" aria-label="Primary navigation" className="nav-links">
      {navigation.map(([path, title, Icon]) => <NavLink key={path} end={path === '/'} to={path} onClick={onNavigate}
        className={({ isActive }) => 'nav-link' + (isActive ? ' active' : '')}>
        <Icon sx={{ fontSize: 19 }} /><span>{title}</span>
      </NavLink>)}
    </Box>
    <Box className="nav-footer">
      <Divider sx={{ borderColor: '#3a534a', mb: 2 }} />
      <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
        <Box className="avatar">{session.email[0].toUpperCase()}</Box>
        <Typography variant="body2" title={session.email} className="profile-email">{session.email}</Typography>
        <IconButton aria-label="Sign out" onClick={signOut} size="small" sx={{ color: '#b4cbc0' }}><LogoutOutlined fontSize="small" /></IconButton>
      </Stack>
    </Box>
  </Box>;
}

function Shell() {
  const { session } = useSession();
  const [mobile, setMobile] = useState(false);
  if (!session) return <Navigate replace to="/login" />;
  return (
    <Box className="app-shell">
      <Box className="desktop-nav"><SideNav /></Box>
      <Drawer open={mobile} onClose={() => setMobile(false)} slotProps={{ paper: { sx: { width: 238 } } }}>
        <SideNav onNavigate={() => setMobile(false)} />
      </Drawer>
      <Box className="workspace">
        <Box component="header" className="top-bar">
          <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
            <IconButton aria-label="Open navigation" onClick={() => setMobile(true)} className="mobile-menu"><MenuOutlined /></IconButton>
            <Typography variant="body2" sx={{ fontWeight: 700 }}>Personal workspace</Typography>
          </Stack>
          <Button component={Link} to="/transactions?new=1" variant="contained" startIcon={<AddOutlined />}>Transaction</Button>
        </Box>
        <Box component="main" className="main-content"><Suspense fallback={<LinearProgress aria-label="Loading page" />}><Outlet /></Suspense></Box>
      </Box>
    </Box>
  );
}

function Auth({ register }) {
  const { api, session, signIn } = useSession();
  const navigate = useNavigate();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [inviteCode, setInviteCode] = useState('');
  const registration = useRemote(register ? '/auth/registration' : null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  if (session) return <Navigate replace to="/" />;
  async function submit(event) {
    event.preventDefault();
    setLoading(true);
    setError('');
    try {
      if (register) await api('/auth/register', { method: 'POST', body: { email, password, inviteCode: inviteCode || null } });
      await signIn({ email, password });
      navigate('/', { replace: true });
    } catch (failure) {
      setError(failure.message);
    } finally {
      setLoading(false);
    }
  }
  return (
    <Box component="main" className="auth-page">
      <Box className="auth-brand"><Brand /></Box>
      <Paper className="auth-card">
        <Typography variant="h1">{register ? 'Create your account' : 'Welcome back'}</Typography>
        {register && <Typography color="text.secondary" sx={{ mt: 1 }}>Use a password with at least 8 characters.</Typography>}
        <Stack component="form" onSubmit={submit} spacing={2} sx={{ mt: 3 }}>
          {(error || registration.error) && <Alert severity="error">{error || registration.error}</Alert>}
          <Field label="Email address" type="email" value={email} onChange={setEmail} autoComplete="email" autoFocus required />
          <Field label="Password" type="password" value={password} onChange={setPassword} required
            autoComplete={register ? 'new-password' : 'current-password'}
            inputProps={register ? { minLength: 8, maxLength: 72 } : { maxLength: 72 }} />
          {register && registration.data?.inviteOnly && <Field label="Invite code" value={inviteCode} onChange={setInviteCode} autoComplete="off" required />}
          <Button variant="contained" type="submit" fullWidth disabled={loading || (register && (registration.loading || Boolean(registration.error)))}
            startIcon={loading ? <AutorenewOutlined /> : undefined}>
            {loading ? 'Working…' : register ? 'Create account' : 'Sign in'}
          </Button>
        </Stack>
        <Typography variant="body2" color="text.secondary" sx={{ mt: 2.5 }}>
          {register ? 'Already registered? ' : 'New here? '}
          <Link to={register ? '/login' : '/register'}>{register ? 'Sign in' : 'Create an account'}</Link>
        </Typography>
      </Paper>
    </Box>
  );
}

export function App() {
  return <Routes>
    <Route path="/login" element={<Auth key="login" register={false} />} />
    <Route path="/register" element={<Auth key="register" register />} />
    <Route element={<Shell />}>
      <Route index element={<Dashboard />} />
      <Route path="accounts" element={<Accounts />} />
      <Route path="transactions" element={<Transactions />} />
      <Route path="budgets" element={<Budgets />} />
      <Route path="goals" element={<Goals />} />
      <Route path="portfolio" element={<Portfolio />} />
      <Route path="portfolio/tax" element={<PortfolioTax />} />
      <Route path="imports/portfolio" element={<PortfolioReconciliation />} />
      <Route path="imports" element={<Imports />} />
      <Route path="imports/statement" element={<BankStatements />} />
      <Route path="imports/rules" element={<StatementRules />} />
      <Route path="settings" element={<Settings />} />
    </Route>
    <Route path="*" element={<Navigate replace to="/" />} />
  </Routes>;
}
