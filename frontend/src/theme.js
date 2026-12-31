import { createTheme } from '@mui/material/styles';

const ink = '#1b2927';
const muted = '#5e6b67';
const line = '#e0e7e1';

export const theme = createTheme({
  palette: {
    primary: { main: '#13604d', dark: '#0e4639', light: '#dcece4', contrastText: '#fff' },
    secondary: { main: '#506bd0' },
    background: { default: '#f5f7f4', paper: '#ffffff' },
    text: { primary: ink, secondary: muted },
    divider: line,
    success: { main: '#16734d' },
    warning: { main: '#9f570b' },
    error: { main: '#ad3831' },
  },
  typography: {
    fontFamily: '"DM Sans Variable", "Segoe UI", sans-serif',
    h1: { fontWeight: 700, fontSize: 'clamp(30px, 3vw, 39px)', letterSpacing: '-.052em', lineHeight: 1.13 },
    h2: { fontWeight: 700, fontSize: 18, letterSpacing: '-.024em', lineHeight: 1.25 },
    subtitle2: { fontWeight: 700 },
    body1: { fontSize: 14.5 },
    body2: { fontSize: 13.5 },
    button: { textTransform: 'none', fontWeight: 700, fontSize: 13.5 },
  },
  shape: { borderRadius: 10 },
  components: {
    MuiButton: { defaultProps: { disableElevation: true }, styleOverrides: { root: { borderRadius: 8, paddingInline: 15, minHeight: 38 } } },
    MuiPaper: { defaultProps: { elevation: 0 } },
    MuiTableCell: { styleOverrides: { root: { whiteSpace: 'nowrap', padding: '13px 16px' }, head: { color: muted, fontWeight: 700, fontSize: 12 } } },
    MuiChip: { styleOverrides: { root: { fontWeight: 650, borderRadius: 8 } } },
    MuiTextField: { defaultProps: { fullWidth: true } },
  },
});
