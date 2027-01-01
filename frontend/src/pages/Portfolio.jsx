import { useState } from 'react';
import { Link } from 'react-router-dom';
import {
  Alert, Box, Button, ButtonBase, Dialog, DialogActions, DialogContent, DialogTitle, LinearProgress,
  Stack, Table, TableBody, TableCell, TableContainer, TableFooter, TableHead, TableRow, Typography,
} from '@mui/material';
import { AddOutlined, ChevronRightRounded } from '@mui/icons-material';
import { endpoint, useCatalog, useRemote, useSession } from '../api';
import { dateLabel, inr, label, number, percent, today } from '../format';
import { DataTable, Field, FormDialog, PageHeader, Panel, RemoteState, SelectField, setField } from '../ui';

const assetClasses = ['EQUITY', 'DEBT', 'GOLD', 'HYBRID', 'OTHER'];
const initialInstrument = { type: 'STOCK', code: '', name: '', exchange: 'NSE', assetClass: 'EQUITY' };

function InstrumentForm({ onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState(initialInstrument);
  return <FormDialog title="Add instrument" onClose={onClose} onSave={async () => {
    await api('/instruments', { method: 'POST', body: { ...form, exchange: form.type === 'STOCK' ? form.exchange : null } });
    onDone();
  }}>
    <SelectField label="Instrument type" options={['STOCK', 'MF']} value={form.type} onChange={setField(setForm, 'type')} required />
    <Box className="form-grid">
      <Field label={form.type === 'MF' ? 'AMFI scheme code' : 'Trading symbol'} value={form.code} onChange={setField(setForm, 'code')} required />
      <Field label="Instrument name" value={form.name} onChange={setField(setForm, 'name')} required />
      {form.type === 'STOCK' && <SelectField label="Exchange" options={['NSE', 'BSE']} value={form.exchange} onChange={setField(setForm, 'exchange')} required />}
      <SelectField label="Asset class" options={assetClasses} value={form.assetClass} onChange={setField(setForm, 'assetClass')} required />
    </Box>
  </FormDialog>;
}

function InvestmentForm({ instruments, priceOnly, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState({ instrumentId: '', type: 'BUY', units: '', price: '', fees: '0', date: today() });
  const choices = instruments.filter((item) => !priceOnly || item.type === 'STOCK').map((item) => ({
    value: item.id, label: item.code + ' · ' + item.name + (item.exchange ? ' · ' + item.exchange : ''),
  }));
  async function save() {
    const { instrumentId, price, date, type, units, fees } = form;
    const base = { instrumentId: Number(instrumentId), price, date };
    const body = priceOnly ? base : { ...base, type, units: type === 'DIVIDEND' ? '1' : units, fees };
    await api(priceOnly ? '/prices' : '/investments', { method: 'POST', body });
    onDone();
  }
  return <FormDialog title={priceOnly ? 'Enter stock price' : 'Record investment'} onClose={onClose} onSave={save}>
    <SelectField label="Instrument" options={choices} value={form.instrumentId} onChange={setField(setForm, 'instrumentId')} required />
    <Box className="form-grid">
      {!priceOnly && <>
        <SelectField label="Type" options={['BUY', 'SELL', 'SIP', 'DIVIDEND']} value={form.type} onChange={setField(setForm, 'type')} required />
        {form.type !== 'DIVIDEND' && <Field label="Units" value={form.units} onChange={setField(setForm, 'units')} required />}
      </>}
      <Field label={priceOnly ? 'Stock price (INR)' : form.type === 'DIVIDEND' ? 'Gross dividend (INR)' : 'Price per unit (INR)'}
        value={form.price} onChange={setField(setForm, 'price')} required />
      <Field type="date" label="Date" value={form.date} onChange={setField(setForm, 'date')} required />
      {!priceOnly && <Field label="Fees (INR)" value={form.fees} onChange={setField(setForm, 'fees')} required />}
    </Box>
  </FormDialog>;
}

function TargetForm({ targets, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState(assetClasses.map((assetClass) => targets.find((item) => item.assetClass === assetClass)
    || { assetClass, targetPercent: '0', driftThreshold: '5' }));
  const total = form.reduce((sum, item) => sum + Number(item.targetPercent), 0);
  function set(index, key, value) {
    setForm((current) => current.map((row, i) => index === i ? { ...row, [key]: value } : row));
  }
  return <FormDialog title="Allocation targets" onClose={onClose} onSave={async () => {
    await api('/portfolio/targets', { method: 'PUT', body: { targets: total === 0 ? [] : form } });
    onDone();
  }}>
    <Typography color="text.secondary">Enter targets totaling 100%, or set all targets to zero to clear them.</Typography>
    {form.map((row, index) => <Stack key={row.assetClass} direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
      <Typography variant="subtitle2" sx={{ flex: '0 0 64px' }}>{label(row.assetClass)}</Typography>
      <Field label="Target %" value={row.targetPercent} onChange={(value) => set(index, 'targetPercent', value)} required />
      <Field label="Drift threshold %" value={row.driftThreshold} onChange={(value) => set(index, 'driftThreshold', value)} required />
    </Stack>)}
    <Typography variant="subtitle2">Total {percent(total)}</Typography>
  </FormDialog>;
}

function Allocation({ data, targets, onEdit }) {
  return <Panel title="Asset allocation" action={<Button onClick={onEdit}>Set targets</Button>}>
    {!data?.length && <Typography color="text.secondary" sx={{ px: 2.5, pb: 2.5 }}>Add holdings or set target weights.</Typography>}
    {data?.map((item) => <Box key={item.assetClass} className="list-line">
      <Stack direction="row" spacing={1} sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
        <Typography variant="subtitle2">{label(item.assetClass)}</Typography>
        <Typography variant="caption" color={item.drifted ? 'warning.main' : 'text.secondary'}>
          {percent(item.currentPercent)}{targets?.length > 0 && ' / ' + percent(item.targetPercent) + ' target'}
        </Typography>
      </Stack>
      <LinearProgress variant="determinate" value={Math.min(100, Number(item.currentPercent))}
        sx={{ mt: 1, height: 6, borderRadius: 5 }} />
    </Box>)}
  </Panel>;
}

function Suggestions({ targets }) {
  const { api } = useSession();
  const [amount, setAmount] = useState('');
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  async function suggest(value) {
    setError('');
    setResult(null);
    setLoading(true);
    try {
      setResult(await api(endpoint('/portfolio/rebalance', { newMoney: value })));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setLoading(false);
    }
  }
  return <Panel title="Rebalance">
    <Box component="form" onSubmit={(event) => { event.preventDefault(); suggest(amount); }} sx={{ px: 2.5, pb: 2.5 }}>
      {!targets?.length && <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>Set allocation targets to compare against your holdings.</Typography>}
      <Stack spacing={1.5}>
        <Field label="New money (INR)" value={amount} onChange={setAmount} helperText="Enter a contribution to see where to invest it without selling." />
        <Box className="actions">
          <Button type="submit" variant="outlined" disabled={loading || !amount || !targets?.length}>Allocate new money</Button>
          <Button type="button" onClick={() => suggest('')} disabled={loading || !targets?.length}>Show buys and sells</Button>
        </Box>
        {error && <Alert severity="error">{error}</Alert>}
        {result?.length === 0 && <Typography variant="body2" color="text.secondary">No suggestions at the current thresholds.</Typography>}
        {result?.map((item) => <Stack key={item.assetClass} direction="row" sx={{ justifyContent: 'space-between' }}>
          <Typography variant="subtitle2">{label(item.assetClass)}</Typography>
          <Typography>{Number(item.amount) < 0 ? 'Sell ' + inr(String(item.amount).replace('-', '')) : 'Buy ' + inr(item.amount)}</Typography>
        </Stack>)}
      </Stack>
    </Box>
  </Panel>;
}

const rupeeAmount = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 });
const gainAmount = (amount) => amount == null ? '—' : rupeeAmount.format(amount);
const gainColor = (amount) => Number(amount) < 0 ? 'error.main' : Number(amount) > 0 ? 'success.dark' : 'text.primary';

function GainBreakdownDialog({ report, onClose }) {
  const { breakdown } = report;
  const showDividends = Number(breakdown.dividends) !== 0;
  const columns = ['Realized', 'Unrealized', ...(showDividends ? ['Dividends'] : []), 'Total'];
  function amounts(row) {
    return [row.realized, row.unrealized, ...(showDividends ? [row.dividends] : []), row.total].map((amount, index) =>
      <TableCell key={columns[index]} align="right" sx={{ color: gainColor(amount), whiteSpace: 'nowrap' }}>
        {gainAmount(amount)}
      </TableCell>);
  }
  return <Dialog open onClose={onClose} fullWidth maxWidth="md" aria-labelledby="financial-year-gain-title">
    <DialogTitle id="financial-year-gain-title">Gain or loss by investment</DialogTitle>
    <DialogContent>
      <Stack spacing={1.5}>
        <Typography variant="body2" color="text.secondary">{dateLabel(report.start)} to {dateLabel(report.end)}</Typography>
        <Typography variant="body2" color="text.secondary">
          Realized gains and losses match sales to the oldest shares first. Shares held at the start of the year use their opening value.
          Unrealized gains and losses use the closing value of the remaining shares.
        </Typography>
        {report.missingPrices.length > 0 && <Alert severity="info">Amounts that need a historical price or NAV are shown as a dash.</Alert>}
        <TableContainer>
          <Table size="small" aria-label="Realized and unrealized gain or loss in rupees">
            <TableHead><TableRow><TableCell>Investment</TableCell>
              {columns.map((title) => <TableCell key={title} align="right">{title}</TableCell>)}
            </TableRow></TableHead>
            <TableBody>{breakdown.investments.map((row) => <TableRow key={row.instrumentId}>
              <TableCell component="th" scope="row">
                <Typography variant="subtitle2">{row.code}{row.exchange && ' · ' + row.exchange}</Typography>
                {row.name !== row.code && <Typography variant="caption" color="text.secondary">{row.name}</Typography>}
              </TableCell>
              {amounts(row)}
            </TableRow>)}</TableBody>
            <TableFooter><TableRow sx={{ '& .MuiTableCell-root': { fontWeight: 700, fontSize: 'inherit' } }}>
              <TableCell component="th" scope="row">Portfolio total</TableCell>
              {amounts({ ...breakdown, total: report.gain })}
            </TableRow></TableFooter>
          </Table>
        </TableContainer>
      </Stack>
    </DialogContent>
    <DialogActions><Button onClick={onClose} autoFocus>Close</Button></DialogActions>
  </Dialog>;
}

function FinancialYearReturns({ revision }) {
  const { api } = useSession();
  const [calendarYear, calendarMonth] = today().split('-').map(Number);
  const currentYear = calendarMonth < 4 ? calendarYear - 1 : calendarYear;
  const [year, setYear] = useState(currentYear - 1);
  const [input, setInput] = useState(String(year));
  const [loadingPrices, setLoadingPrices] = useState(false);
  const [notice, setNotice] = useState(null);
  const [showBreakdown, setShowBreakdown] = useState(false);
  const remote = useRemote(endpoint('/portfolio/returns', { year, revision }));
  const report = remote.data?.year === year ? remote.data : null;
  const missing = report?.missingPrices ?? [];

  function viewYear(event) {
    event.preventDefault();
    setNotice(null);
    setShowBreakdown(false);
    setYear(Number(input));
  }

  async function fetchPrices() {
    setLoadingPrices(true);
    setNotice(null);
    try {
      const result = await api(endpoint('/portfolio/returns/prices', { year }), { method: 'POST' });
      if (result.tryAgain) {
        setNotice({ severity: 'info', text: 'Available prices were saved. Try again in a minute for the remaining stocks.' });
      } else if (result.report.missingPrices.some((price) => price.type === 'STOCK')) {
        setNotice({ severity: 'info', text: 'Some historical stock prices are still unavailable from the feed.' });
      }
    } catch (failure) {
      setNotice({ severity: 'error', text: failure.message });
    } finally {
      remote.refresh();
      setLoadingPrices(false);
    }
  }

  return <Panel title="Financial-year returns">
    <Stack spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
      <Box component="form" onSubmit={viewYear} className="actions">
        <Field label="Financial year starting April" type="number" value={input} onChange={setInput} required
          slotProps={{ htmlInput: { min: 1900, max: currentYear, step: 1 } }} />
        <Button type="submit" variant="outlined" disabled={loadingPrices}>View year</Button>
        {missing.some((price) => price.type === 'STOCK') && <Button variant="outlined" onClick={fetchPrices}
          disabled={loadingPrices || remote.loading}>{loadingPrices ? 'Fetching historical prices…' : 'Fetch historical prices'}</Button>}
      </Box>
      {notice && <Alert severity={notice.severity}>{notice.text}</Alert>}
      <RemoteState {...remote} hasData={Boolean(report)}>
        {report && <>
          <Typography variant="body2" color="text.secondary">{dateLabel(report.start)} to {dateLabel(report.end)}</Typography>
          <Box className="card-grid">
            <Box><Typography className="metric-label">XIRR (annualized)</Typography>
              <Typography variant="h6">{percent(report.xirrPercent)}</Typography></Box>
            <Box>
              <Typography className="metric-label">Gain or loss</Typography>
              {report.breakdown?.investments.length > 0 ?
                <ButtonBase onClick={() => setShowBreakdown(true)} aria-haspopup="dialog"
                  aria-label={`View gain or loss breakdown, ${gainAmount(report.gain)}`}
                  sx={{ color: gainColor(report.gain), borderRadius: 1, textDecoration: 'underline', textUnderlineOffset: '3px',
                    '&.Mui-focusVisible': { outline: '2px solid', outlineOffset: '3px' } }}>
                  <Typography variant="h6" component="span">{gainAmount(report.gain)}</Typography>
                  <ChevronRightRounded fontSize="small" />
                </ButtonBase> : <Typography variant="h6">{gainAmount(report.gain)}</Typography>}
            </Box>
            {[
              ['Opening value', inr(report.opening.value)], ['Closing value', inr(report.closing.value)]].map(([title, value]) =>
              <Box key={title}><Typography className="metric-label">{title}</Typography>
                <Typography variant="h6">{value}</Typography></Box>)}
          </Box>
          {[['Opening prices', report.opening], ['Closing prices', report.closing]].map(([name, value]) =>
            value.latestPriceDate && <Typography key={name} variant="caption" color="text.secondary">
              {name} as of {dateLabel(value.earliestPriceDate)}
              {value.earliestPriceDate !== value.latestPriceDate && ' to ' + dateLabel(value.latestPriceDate)}
            </Typography>)}
          {missing.length > 0 && <Alert severity="info">
            Missing prices or NAVs near the valuation date for {missing.map((price) => `${price.code} (${dateLabel(price.asOf)})`).join(', ')}.
          </Alert>}
          {showBreakdown && report.breakdown?.investments.length > 0 &&
            <GainBreakdownDialog report={report} onClose={() => setShowBreakdown(false)} />}
        </>}
      </RemoteState>
    </Stack>
  </Panel>;
}

export function Portfolio() {
  const { api } = useSession();
  const [page, setPage] = useState(0);
  const [dialog, setDialog] = useState(null);
  const [refreshingPrices, setRefreshingPrices] = useState(false);
  const [priceNotice, setPriceNotice] = useState(null);
  const [returnsRevision, setReturnsRevision] = useState(0);
  const holdings = useRemote(endpoint('/portfolio/holdings', { page }));
  const summary = useRemote('/portfolio/summary');
  const allocation = useRemote('/portfolio/allocation');
  const targets = useRemote('/portfolio/targets');
  const instruments = useCatalog('/instruments');
  const error = summary.error || allocation.error || targets.error || instruments.error;
  const close = () => setDialog(null);
  function refresh() {
    holdings.refresh();
    summary.refresh();
    allocation.refresh();
    targets.refresh();
    setReturnsRevision((revision) => revision + 1);
  }
  async function refreshPrices() {
    setRefreshingPrices(true);
    setPriceNotice(null);
    try {
      const { holdings: stockCount, pricesReceived, fundHoldings, navsReceived, stockWarning } =
        await api('/portfolio/prices/refresh', { method: 'POST' });
      refresh();
      const messages = [];
      if (stockCount) messages.push(`Closing prices for ${pricesReceived} of ${stockCount} stock and ETF holdings.`);
      if (fundHoldings) messages.push(`NAVs for ${navsReceived} of ${fundHoldings} mutual fund holdings.`);
      if (stockWarning) messages.push(stockWarning);
      setPriceNotice({
        severity: stockWarning || pricesReceived < stockCount || navsReceived < fundHoldings
          ? 'warning' : messages.length ? 'success' : 'info',
        text: messages.join(' ') || 'There are no open holdings to refresh.',
      });
    } catch (failure) {
      setPriceNotice({ severity: 'error', text: failure.message });
    } finally {
      setRefreshingPrices(false);
    }
  }
  return <>
    <PageHeader title="Portfolio" description="Review your stocks, mutual funds and investment returns.">
      <Box className="actions">
        <Button component={Link} to="/portfolio/tax" variant="outlined">Tax report</Button>
        <Button variant="outlined" onClick={() => setDialog('instrument')}>Add instrument</Button>
        <Button variant="outlined" onClick={refreshPrices} disabled={refreshingPrices}>{refreshingPrices ? 'Refreshing prices…' : 'Refresh prices'}</Button>
        <Button variant="outlined" onClick={() => setDialog('price')}>Enter price</Button>
        <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog('investment')}>Record investment</Button>
      </Box>
    </PageHeader>
    {error && <Alert severity="error" sx={{ mb: 2 }}>{error}</Alert>}
    {priceNotice && <Alert severity={priceNotice.severity} sx={{ mb: 2 }}>{priceNotice.text}</Alert>}
    <Box className="card-grid">
      {[['Total invested', inr(summary.data?.invested)], ['Current value', inr(summary.data?.currentValue)],
        ['Absolute return', inr(summary.data?.absoluteReturn)], ['XIRR', percent(summary.data?.xirrPercent)]].map(([title, value]) =>
        <Panel className="metric" key={title}><Typography className="metric-label">{title}</Typography>
          <Typography className="metric-value">{value}</Typography></Panel>)}
    </Box>
    {summary.data?.missingPrices > 0 && <Alert severity="info" sx={{ mb: 2 }}>
      {summary.data.missingPrices} holdings need a price before total returns can be calculated.
    </Alert>}
    <Box sx={{ mb: 2 }}><FinancialYearReturns revision={returnsRevision} /></Box>
    <Panel title="Holdings">
      <RemoteState {...holdings} hasData={Boolean(holdings.data)}>
        <DataTable columns={['Instrument', 'Units', 'Average cost', 'Latest price', 'Current value', 'Return', 'XIRR']}
          rows={holdings.data?.items || []} page={holdings.data} onPage={setPage} empty="No investments yet"
          render={(row) => <TableRow key={row.instrument.id}>
            <TableCell><Typography variant="subtitle2">{row.instrument.name}</Typography>
              <Typography variant="caption" color="text.secondary">{row.instrument.code} · {label(row.instrument.assetClass)}</Typography>
            </TableCell>
            <TableCell>{number(row.units)}</TableCell><TableCell>{inr(row.averageCost)}</TableCell>
            <TableCell>{inr(row.currentPrice)}{row.priceDate && <Typography display="block" variant="caption" color="text.secondary">{dateLabel(row.priceDate)}</Typography>}</TableCell>
            <TableCell>{inr(row.currentValue)}</TableCell><TableCell>{percent(row.absoluteReturnPercent)}</TableCell>
            <TableCell>{percent(row.xirrPercent)}</TableCell>
          </TableRow>} />
      </RemoteState>
    </Panel>
    <Box className="dashboard-lower" sx={{ mt: 2 }}>
      <Allocation data={allocation.data} targets={targets.data} onEdit={() => setDialog('targets')} />
      <Suggestions targets={targets.data} />
    </Box>
    {dialog === 'instrument' && <InstrumentForm onClose={close} onDone={() => { instruments.refresh(); refresh(); }} />}
    {(dialog === 'investment' || dialog === 'price') && <InvestmentForm instruments={instruments.items} priceOnly={dialog === 'price'} onClose={close} onDone={refresh} />}
    {dialog === 'targets' && <TargetForm targets={targets.data || []} onClose={close} onDone={refresh} />}
  </>;
}
