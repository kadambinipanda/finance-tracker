import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Box, Button, LinearProgress, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { AddOutlined } from '@mui/icons-material';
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

export function Portfolio() {
  const [page, setPage] = useState(0);
  const [dialog, setDialog] = useState(null);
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
  }
  return <>
    <PageHeader title="Portfolio" description="Review your stocks, mutual funds and investment returns.">
      <Box className="actions">
        <Button component={Link} to="/portfolio/tax" variant="outlined">Tax report</Button>
        <Button variant="outlined" onClick={() => setDialog('instrument')}>Add instrument</Button>
        <Button variant="outlined" onClick={() => setDialog('price')}>Enter price</Button>
        <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog('investment')}>Record investment</Button>
      </Box>
    </PageHeader>
    {error && <Alert severity="error" sx={{ mb: 2 }}>{error}</Alert>}
    <Box className="card-grid">
      {[['Total invested', inr(summary.data?.invested)], ['Current value', inr(summary.data?.currentValue)],
        ['Absolute return', inr(summary.data?.absoluteReturn)], ['XIRR', percent(summary.data?.xirrPercent)]].map(([title, value]) =>
        <Panel className="metric" key={title}><Typography className="metric-label">{title}</Typography>
          <Typography className="metric-value">{value}</Typography></Panel>)}
    </Box>
    {summary.data?.missingPrices > 0 && <Alert severity="info" sx={{ mb: 2 }}>
      {summary.data.missingPrices} holdings need a price before total returns can be calculated.
    </Alert>}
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
