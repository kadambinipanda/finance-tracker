import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Box, Button, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { FileUploadOutlined } from '@mui/icons-material';
import { useSession } from '../api';
import { dateLabel } from '../format';
import { DataTable, Field, PageHeader, Panel, StatusChip } from '../ui';

const statuses = { READY: 'Ready to apply', MATCHED: 'Matched', REVIEW: 'Needs review' };
const pageSize = 25;

export function PortfolioReconciliation() {
  const { api } = useSession();
  const [file, setFile] = useState(null);
  const [password, setPassword] = useState('');
  const [preview, setPreview] = useState(null);
  const [applied, setApplied] = useState(null);
  const [page, setPage] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function send(action, workbook = file, workbookPassword = password) {
    if (!workbook) return;
    setBusy(true);
    setError('');
    try {
      if (workbook.size > 10_000_000) throw new Error('Choose a Zerodha workbook under 10 MB.');
      const body = new FormData();
      body.append('file', workbook);
      if (workbookPassword) body.append('password', workbookPassword);
      if (action === 'apply') body.append('revision', preview.revision);
      const result = await api('/portfolio/reconciliation/' + action, { method: 'POST', body });
      if (action === 'preview') {
        setPreview(result);
        setPage(0);
      } else {
        setApplied(result);
        setPassword('');
      }
    } catch (failure) {
      setError(failure.message);
      if (failure.status === 409) setPreview(null);
    } finally {
      setBusy(false);
    }
  }

  function choose(event) {
    const workbook = event.target.files?.[0];
    if (!workbook) return;
    setFile(workbook);
    setPassword('');
    setPreview(null);
    setApplied(null);
    send('preview', workbook, '');
    event.target.value = '';
  }

  return <>
    <PageHeader title="Reconcile portfolio" description="Upload a Zerodha holdings statement or Tax P&L to match it against imported trades.">
      <Button component={Link} to="/imports" variant="outlined">Back to imports</Button>
    </PageHeader>
    {error && <Alert severity="error" sx={{ mb: 2 }}>{error}</Alert>}
    {applied && <Alert severity="success" sx={{ mb: 2 }}
      action={<Button component={Link} to={preview.kind === 'TAX_PNL' ? '/portfolio/tax' : '/portfolio'}>
        {preview.kind === 'TAX_PNL' ? 'Tax report' : 'Portfolio'}
      </Button>}>
      Applied {applied.corporateActions} corporate actions and {applied.intradayMatches} intraday matches.
    </Alert>}
    <Stack spacing={2}>
      <Panel title="Choose a Zerodha workbook">
        <Stack spacing={1.5} sx={{ px: 2.5, pb: 2.5 }}>
          <Box className="actions">
            <Button component="label" variant="outlined" startIcon={<FileUploadOutlined />} disabled={busy}>
              Choose workbook
              <input type="file" accept=".xls,.xlsx" hidden onChange={choose} />
            </Button>
            {file && <Typography variant="body2">{file.name}</Typography>}
          </Box>
          {file && !preview && <>
            <Field label="Workbook password, if protected" type="password" value={password}
              onChange={setPassword} disabled={busy} />
            <Box><Button onClick={() => send('preview')} disabled={busy}>{busy ? 'Reading workbook…' : 'Review workbook'}</Button></Box>
          </>}
        </Stack>
      </Panel>
      {preview && <Panel title={preview.kind === 'HOLDINGS' ? 'Equity holdings review' : 'Tax P&L review'}
        action={!applied && preview.ready > 0 &&
          <Button variant="contained" disabled={busy} onClick={() => send('apply')}>
            {busy ? 'Applying…' : 'Apply ' + preview.ready + ' matched ' + (preview.ready === 1 ? 'change' : 'changes')}
          </Button>}>
        <DataTable columns={['Symbol', 'Date', 'Status', 'Details']}
          rows={preview.rows.slice(page * pageSize, (page + 1) * pageSize)}
          page={{ page, total: preview.rows.length }} onPage={setPage}
          empty="This report has no rows to reconcile." render={(row, index) => <TableRow key={row.symbol + '-' + row.date + '-' + index}>
            <TableCell>{row.symbol}</TableCell>
            <TableCell>{dateLabel(row.date)}</TableCell>
            <TableCell><StatusChip value={applied && row.state === 'READY' ? 'Applied' : statuses[row.state]} /></TableCell>
            <TableCell>
              {row.message}
              {row.sourceUrl && <Button component="a" href={row.sourceUrl} target="_blank" rel="noreferrer" size="small">Source</Button>}
            </TableCell>
          </TableRow>} />
      </Panel>}
    </Stack>
  </>;
}
