import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Box, Button, Divider, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { FileUploadOutlined } from '@mui/icons-material';
import { useCatalog, useSession } from '../api';
import { dateLabel, inr, label, number } from '../format';
import { DataTable, Field, numberOrNull, optionsFor, PageHeader, Panel, SelectField, StatusChip } from '../ui';
import { ImportTemplates } from './ImportTemplates';
import { ImportHistory } from './ImportHistory';

const cashFields = [
  ['date', 'Date', true], ['amount', 'Amount', true], ['description', 'Description', true],
  ['type', 'Type'], ['merchant', 'Merchant'], ['notes', 'Notes'],
];
const investmentFields = [
  ['date', 'Trade date', true], ['type', 'Side', true], ['units', 'Units', true], ['price', 'Price or NAV', true],
  ['code', 'Trading symbol'], ['exchange', 'Stock exchange'], ['schemeCode', 'AMFI scheme code'], ['isin', 'ISIN'],
  ['name', 'Stock or fund name'], ['segment', 'Segment'], ['fees', 'Fees'], ['status', 'Order status'], ['externalId', 'Trade reference'],
];

export function Imports() {
  const { api } = useSession();
  const [source, setSource] = useState('GENERIC');
  const [file, setFile] = useState(null);
  const [csv, setCsv] = useState('');
  const [password, setPassword] = useState('');
  const [worksheets, setWorksheets] = useState([]);
  const [worksheet, setWorksheet] = useState('');
  const [worksheetRows, setWorksheetRows] = useState([]);
  const [headers, setHeaders] = useState([]);
  const [mapping, setMapping] = useState({});
  const [settings, setSettings] = useState({ accountId: '', incomeCategoryId: '', expenseCategoryId: '' });
  const [stockExchange, setStockExchange] = useState('');
  const [preview, setPreview] = useState(null);
  const [committed, setCommitted] = useState(null);
  const [rowPage, setRowPage] = useState(0);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const accounts = useCatalog('/accounts');
  const categories = useCatalog('/categories');
  const isCash = source === 'GENERIC';
  const isExcel = /\.xlsx?$/i.test(file?.name || '');

  function clearMapping() {
    setCsv('');
    setHeaders([]);
    setMapping({});
    setWorksheetRows([]);
    setPreview(null);
    setCommitted(null);
    setError('');
    setRowPage(0);
  }

  function reset() {
    clearMapping();
    setPassword('');
    setWorksheets([]);
    setWorksheet('');
    setStockExchange('');
  }

  async function run(action) {
    setPending(true);
    setError('');
    try {
      await action();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  function mapColumns() {
    run(async () => {
      if (isExcel) {
        if (file.size > 10_000_000) throw new Error('Choose an Excel tradebook under 10 MB.');
        const body = new FormData();
        body.append('file', file);
        body.append('source', source);
        if (password) body.append('password', password);
        if (worksheet !== '') body.append('sheet', worksheet);
        const result = await api('/imports/spreadsheet/mapping', { method: 'POST', body });
        setWorksheets(result.sheets);
        setWorksheet(result.sheet ?? '');
        setWorksheetRows(result.rowNumbers);
        setCsv(result.csv ?? '');
        setHeaders(result.mapping?.headers ?? []);
        setMapping(result.mapping?.suggested ?? {});
      } else {
        if (file.size > 2_000_000) throw new Error('Select a CSV file under 2 MB.');
        const contents = await file.text();
        const result = await api('/imports/mapping', { method: 'POST', body: { source, csv: contents } });
        setCsv(contents);
        setHeaders(result.headers);
        setMapping(result.suggested);
      }
      setPreview(null);
      setCommitted(null);
    });
  }

  function previewRows(event) {
    event.preventDefault();
    run(async () => {
      const selection = Object.fromEntries(Object.entries(settings).map(([key, value]) => [key, numberOrNull(value)]));
      setPreview(await api('/imports', { method: 'POST', body: { source, csv, mapping, ...selection, stockExchange: stockExchange || null } }));
      setRowPage(0);
      setCommitted(null);
    });
  }

  function commit() {
    run(async () => {
      setCommitted(await api('/imports/' + preview.batch.id + '/commit', { method: 'POST' }));
    });
  }

  const ready = preview?.rows.filter((row) => row.state === 'READY').length || 0;
  const newInstruments = new Set(preview?.rows.filter((row) => row.state === 'READY' && row.newInstrument)
    .map(({ newInstrument }) => `${newInstrument.type}/${newInstrument.code}/${newInstrument.exchange ?? ''}`)).size;
  const duplicates = preview?.batch.duplicateRows || 0;
  const errors = preview ? preview.batch.totalRows - ready - duplicates : 0;
  return <>
    <PageHeader title="Imports" description="Map columns and review trades or transactions before saving them.">
      <Button component={Link} to="/imports/portfolio" variant="outlined">Reconcile holdings or tax</Button>
      <Button component={Link} to="/imports/statement" variant="outlined">Import PDF or Excel statement</Button>
    </PageHeader>
    {(error || accounts.error || categories.error) && <Alert severity="error" sx={{ mb: 2 }}>{error || accounts.error || categories.error}</Alert>}
    <Panel title={isCash ? 'Choose a CSV file' : 'Choose a tradebook'}>
      <Stack spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
        <Box className="form-grid">
          <SelectField label="Import source" options={['GENERIC', 'ZERODHA', 'GROWW']} value={source}
            onChange={(value) => { if (value === 'GENERIC' && isExcel) setFile(null); setSource(value); reset(); }} disabled={pending} required />
          <Box className="actions">
            <Button component="label" variant="outlined" startIcon={<FileUploadOutlined />} disabled={pending}>
              Choose file
              <input type="file" accept={isCash ? '.csv,text/csv' : '.csv,.xls,.xlsx'} hidden onChange={(event) => {
                if (!event.target.files?.length) return;
                setFile(event.target.files[0]);
                event.target.value = '';
                reset();
              }} />
            </Button>
            {file && <Typography variant="body2" sx={{ overflowWrap: 'anywhere' }}>{file.name}</Typography>}
          </Box>
        </Box>
        {!isCash && <Typography variant="body2" color="text.secondary">
          Use a CSV, XLS or XLSX of completed trades. Finance Tracker can add stocks by symbol and exchange, and funds by AMFI scheme code or ISIN.
        </Typography>}
        {isExcel && <Field label="Workbook password (if protected)" type="password" value={password}
          onChange={setPassword} disabled={pending} autoComplete="off" />}
        {worksheets.length > 1 && <SelectField label="Trade worksheet" value={worksheet}
          options={worksheets.map((sheet) => ({ value: sheet.index, label: sheet.name }))}
          onChange={(value) => { setWorksheet(value); clearMapping(); }} disabled={pending} />}
        <Box><Button variant="contained" disabled={!file || pending || (worksheets.length > 1 && worksheet === '')}
          onClick={mapColumns}>Map columns</Button></Box>
      </Stack>
    </Panel>
    {headers.length > 0 && <Box sx={{ mt: 2 }}>
      <Panel title="Column mapping">
        <Stack component="form" onSubmit={previewRows} spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
          <Box className="form-grid">
            {(isCash ? cashFields : investmentFields).map(([key, title, required]) => <SelectField key={key} label={title}
              value={mapping[key] || ''} options={headers.map((column) => ({ value: column, label: column }))}
              onChange={(value) => { setMapping({ ...mapping, [key]: value }); setPreview(null); }} disabled={pending}
              required={Boolean(required)} optional={!required} placeholder="Unmapped" />)}
          </Box>
          <ImportTemplates key={source} source={source} headers={headers} mapping={mapping} disabled={pending}
            onLoad={(fields) => { setMapping(fields); setPreview(null); }} />
          {isCash ? <>
            <Divider />
            <Box className="form-grid">
              <SelectField label="Ledger account" value={settings.accountId} options={optionsFor(accounts.items)}
                onChange={(value) => { setSettings({ ...settings, accountId: value }); setPreview(null); }} required />
              {['INCOME', 'EXPENSE'].map((type) => {
                const key = type.toLowerCase() + 'CategoryId';
                return <SelectField key={type} label={label(type) + ' category'} value={settings[key]} optional placeholder="Unassigned"
                  options={optionsFor(categories.items.filter((item) => item.type === type))}
                  onChange={(value) => { setSettings({ ...settings, [key]: value }); setPreview(null); }} />;
              })}
            </Box>
          </> : <SelectField label="Default stock exchange" value={stockExchange} options={['NSE', 'BSE']} optional
            placeholder="Use the file" disabled={pending} helperText="Use this only for stock rows without an exchange in the file."
            onChange={(value) => { setStockExchange(value); setPreview(null); }} />}
          <Box><Button type="submit" variant="contained" disabled={pending}>Preview rows</Button></Box>
        </Stack>
      </Panel>
    </Box>}
    {preview && <Box sx={{ mt: 2 }}>
      <Panel title="Import preview" action={<Button variant="contained" onClick={commit} disabled={pending || Boolean(committed) || !ready}>
        Commit {ready} {ready === 1 ? 'row' : 'rows'}
      </Button>}>
        <Box sx={{ px: 2.5, pb: 2 }}>
          {committed ? <Alert severity="success">Imported {committed.importedRows}, skipped {committed.duplicateRows} duplicates and {errors} rows with errors.</Alert>
            : <Typography color="text.secondary">{ready} ready · {duplicates} duplicates · {errors} with errors
              {newInstruments > 0 && ` · ${newInstruments} new ${newInstruments === 1 ? 'instrument' : 'instruments'}`}</Typography>}
        </Box>
        <DataTable columns={['Row', 'Date', isCash ? 'Description' : 'Instrument', isCash ? 'Amount' : 'Units', 'Status', 'Details']}
          rows={preview.rows.slice(rowPage * 25, (rowPage + 1) * 25)} page={{ total: preview.rows.length, page: rowPage }}
          onPage={setRowPage} empty="No import rows"
          render={(row) => <TableRow key={row.number}>
            <TableCell>{worksheetRows[row.number - 2] ?? row.number}</TableCell>
            <TableCell>{dateLabel(row.transaction?.date || row.investment?.date)}</TableCell>
            <TableCell>{row.transaction?.description || row.newInstrument?.name || row.code || '—'}</TableCell>
            <TableCell>{isCash ? inr(row.transaction?.amount) : number(row.investment?.units)}</TableCell>
            <TableCell><StatusChip value={row.state} /></TableCell>
            <TableCell sx={{ whiteSpace: 'normal' }}>{row.message || (row.newInstrument && (committed ? 'New instrument' : 'Added on commit')) || '—'}</TableCell>
          </TableRow>} />
      </Panel>
    </Box>}
    <Box sx={{ mt: 2 }}><ImportHistory key={committed?.id ?? 'history'} /></Box>
  </>;
}
