import { useState } from 'react';
import { Alert, Box, Button, IconButton, LinearProgress, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { AddOutlined, CalculateOutlined, DeleteOutline, EditOutlined } from '@mui/icons-material';
import { endpoint, useCatalog, useRemote, useSession } from '../api';
import { dateLabel, inr, label, monthLabel } from '../format';
import {
  DataTable, DeleteDialog, Field, FormDialog, numberOrNull, optionsFor, PageHeader,
  Panel, RemoteState, SelectField, setField, StatusChip,
} from '../ui';

const blank = { name: '', targetAmount: '', targetDate: '', expectedReturn: '0', inflationRate: '0',
  priority: 'MEDIUM', status: 'ACTIVE', currentSavings: '0', monthlyContribution: '0', allocations: [] };
const emptySimulation = { goalId: '', targetAmount: '', targetDate: '', expectedReturn: '' };

function AllocationFields({ form, setForm, accounts, holdings }) {
  const choices = [
    ...accounts.map((item) => ({ value: 'a:' + item.id, label: 'Account · ' + item.name })),
    ...holdings.map((item) => ({ value: 'i:' + item.instrument.id, label: 'Holding · ' + item.instrument.name })),
  ];
  function change(index, patch) {
    setForm((state) => ({ ...state, allocations: state.allocations.map((link, position) => position === index ? { ...link, ...patch } : link) }));
  }
  return <>
    {form.allocations.map((allocation, index) => <Stack direction="row" spacing={1} key={index} sx={{ alignItems: 'center' }}>
      <SelectField label="Account or holding" options={choices}
        value={allocation.accountId ? 'a:' + allocation.accountId : allocation.instrumentId ? 'i:' + allocation.instrumentId : ''}
        onChange={(value) => {
          const [kind, id] = value.split(':');
          change(index, { accountId: kind === 'a' ? Number(id) : null, instrumentId: kind === 'i' ? Number(id) : null });
        }} required />
      <Field label="Allocation %" value={allocation.percent} onChange={(percent) => change(index, { percent })}
        sx={{ width: 135 }} required />
      <IconButton aria-label={'Remove allocation ' + (index + 1)}
        onClick={() => setForm((state) => ({ ...state, allocations: state.allocations.filter((_, i) => i !== index) }))}>
        <DeleteOutline fontSize="small" />
      </IconButton>
    </Stack>)}
    {choices.length > 0 && <Box><Button startIcon={<AddOutlined />} onClick={() => setForm((state) => ({
      ...state, allocations: [...state.allocations, { accountId: null, instrumentId: null, percent: '100' }],
    }))}>Link account or holding</Button></Box>}
  </>;
}

function GoalForm({ item, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState(item ? { ...item.goal, allocations: item.allocations } : blank);
  const accounts = useCatalog('/accounts');
  const holdings = useCatalog('/portfolio/holdings');
  async function save() {
    const { id, ...body } = form;
    await api(id ? '/goals/' + id : '/goals', { method: id ? 'PUT' : 'POST', body });
    onDone();
  }
  return <FormDialog title={item ? 'Edit goal' : 'New goal'} onClose={onClose} onSave={save}>
    <Field label="Goal name" value={form.name} onChange={setField(setForm, 'name')} required autoFocus />
    <Box className="form-grid">
      <Field label="Target amount (INR)" value={form.targetAmount} onChange={setField(setForm, 'targetAmount')} required />
      <Field label="Target date" type="date" value={form.targetDate} onChange={setField(setForm, 'targetDate')} required />
      <Field label="Expected annual return %" value={form.expectedReturn} onChange={setField(setForm, 'expectedReturn')} required />
      <Field label="Annual inflation %" value={form.inflationRate} onChange={setField(setForm, 'inflationRate')} required />
      <Field label="Savings outside linked assets (INR)" value={form.currentSavings} onChange={setField(setForm, 'currentSavings')} required />
      <Field label="Current monthly contribution (INR)" value={form.monthlyContribution} onChange={setField(setForm, 'monthlyContribution')} required />
      <SelectField label="Priority" value={form.priority} options={['LOW', 'MEDIUM', 'HIGH']} onChange={setField(setForm, 'priority')} required />
      <SelectField label="Status" value={form.status} options={['ACTIVE', 'COMPLETED', 'PAUSED']} onChange={setField(setForm, 'status')} required />
    </Box>
    {(accounts.error || holdings.error) && <Alert severity="error">{accounts.error || holdings.error}</Alert>}
    <AllocationFields form={form} setForm={setForm} accounts={accounts.items} holdings={holdings.items} />
  </FormDialog>;
}

function Simulator({ goals }) {
  const { api } = useSession();
  const [form, setForm] = useState(emptySimulation);
  const [result, setResult] = useState(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);

  function clear() {
    setForm(emptySimulation);
    setResult(null);
    setError('');
  }

  async function simulate(event) {
    event.preventDefault();
    setLoading(true);
    setError('');
    setResult(null);
    try {
      const { goalId, ...values } = form;
      setResult(await api('/goals/simulate', { method: 'POST',
        body: { goalId: numberOrNull(goalId), ...Object.fromEntries(Object.entries(values).map(([key, value]) => [key, value || null])) } }));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setLoading(false);
    }
  }
  return <Panel title="What-if planner">
    <Box component="form" onSubmit={simulate} sx={{ px: 2.5, pb: 2.5 }}>
      <Box className="form-grid">
        <SelectField label="Goal" value={form.goalId} options={optionsFor(goals.map((item) => item.goal))}
          onChange={(value) => { setField(setForm, 'goalId')(value); setResult(null); }} optional placeholder="Standalone simulation" />
        <Field label="Target amount (INR)" value={form.targetAmount} onChange={setField(setForm, 'targetAmount')} required={!form.goalId} />
        <Field label="Target date" type="date" value={form.targetDate} onChange={setField(setForm, 'targetDate')} required={!form.goalId} />
        <Field label="Expected annual return %" value={form.expectedReturn} onChange={setField(setForm, 'expectedReturn')} />
      </Box>
      <Stack direction="row" spacing={1} sx={{ mt: 2 }}>
        <Button type="submit" variant="outlined" startIcon={<CalculateOutlined />} disabled={loading}>Calculate</Button>
        <Button type="button" onClick={clear} disabled={loading}>Clear</Button>
      </Stack>
      {error && <Alert severity="error" sx={{ mt: 2 }}>{error}</Alert>}
      {result && <Stack sx={{ mt: 2 }} spacing={1} role="status">
        <Stack direction="row" spacing={1.5} sx={{ alignItems: 'center' }}>
          <Typography variant="subtitle2">{result.calculation.months ? inr(result.calculation.requiredMonthly) + ' per month'
            : inr(result.calculation.neededNow) + ' needed now'}</Typography>
          <StatusChip value={result.calculation.progress} />
        </Stack>
        <Typography variant="body2" color="text.secondary">Inflation-adjusted target {inr(result.calculation.inflatedTarget)}</Typography>
        {result.unavailableLinks > 0 && <Alert severity="info">Some linked holdings have no available value.</Alert>}
      </Stack>}
    </Box>
  </Panel>;
}

function SavingsSuggestion() {
  const [date, setDate] = useState('');
  const [alreadySaved, setAlreadySaved] = useState('');
  const [path, setPath] = useState('/goals/savings-suggestion');
  const remote = useRemote(path);
  const suggestion = remote.data;

  function estimate(event) {
    event.preventDefault();
    const next = endpoint('/goals/savings-suggestion', { date, alreadySaved });
    if (next === path) remote.refresh();
    else setPath(next);
  }

  return <Panel title="Savings suggestions">
    <Stack spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
      <RemoteState {...remote} hasData={Boolean(suggestion)}>
        {suggestion?.monthsWithHistory === 0 && <Typography color="text.secondary">
          Record income and expenses for at least one completed month to see a suggestion.
        </Typography>}
        {suggestion?.monthsWithHistory > 0 && <Box role="status">
          <Typography variant="subtitle1" fontWeight={700}>{inr(suggestion.monthlyTarget)} per month</Typography>
          <Typography variant="body2" color="text.secondary">
            Based on an average of {inr(suggestion.averageNetSavings)} left after spending and savings contributions across {suggestion.monthsWithHistory} recorded {suggestion.monthsWithHistory === 1 ? 'month' : 'months'}, through {monthLabel(suggestion.lastMonth)}.
          </Typography>
          {suggestion.affordableTarget !== null && <Typography variant="subtitle2" sx={{ mt: 1 }}>
            {inr(suggestion.affordableTarget)} affordable by the selected date
          </Typography>}
        </Box>}
      </RemoteState>
      <Box component="form" onSubmit={estimate}>
        <Box className="form-grid">
          <Field label="Savings target date" type="date" value={date} onChange={setDate} required />
          <Field label="Already set aside (INR)" value={alreadySaved} onChange={setAlreadySaved} />
        </Box>
        <Button type="submit" variant="outlined" disabled={remote.loading} sx={{ mt: 2 }}>Estimate target by date</Button>
      </Box>
    </Stack>
  </Panel>;
}

export function Goals() {
  const { api } = useSession();
  const [page, setPage] = useState(0);
  const [dialog, setDialog] = useState(null);
  const [removal, setRemoval] = useState(null);
  const remote = useRemote(endpoint('/goals', { page }));
  const goals = useCatalog('/goals');
  function refresh() {
    remote.refresh();
    goals.refresh();
  }
  return <>
    <PageHeader title="Goals" description="Plan targets and work out how much to set aside each month.">
      <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog({})}>New goal</Button>
    </PageHeader>
    <Panel className="goal-table">
      <RemoteState {...remote} hasData={Boolean(remote.data)}>
        <DataTable columns={['Goal', 'Target', 'Due date', 'Required contribution', 'Progress', 'Actions']}
          rows={remote.data?.items || []} page={remote.data} onPage={setPage} empty="No goals yet"
          render={(item) => {
            const { goal, plan } = item;
            return <TableRow key={goal.id}>
              <TableCell sx={{ minWidth: 165 }}><Typography variant="subtitle2">{goal.name}</Typography>
                <Typography variant="caption" color="text.secondary">{label(goal.priority)} priority · {label(goal.status)}</Typography>
              </TableCell>
              <TableCell>{inr(plan.calculation.inflatedTarget)}</TableCell><TableCell>{dateLabel(goal.targetDate)}</TableCell>
              <TableCell>{plan.calculation.months > 0 ? inr(plan.calculation.requiredMonthly) + ' / month' : inr(plan.calculation.neededNow) + ' now'}
                {plan.unavailableLinks > 0 && <Typography display="block" variant="caption" color="text.secondary">Linked value unavailable</Typography>}
              </TableCell>
              <TableCell><StatusChip value={plan.calculation.progress} />
                <LinearProgress variant="determinate" sx={{ mt: 1, borderRadius: 6, height: 4 }}
                  value={Math.min(100, (Number(plan.currentSavings) + Number(plan.linkedSavings)) * 100 / Number(plan.calculation.inflatedTarget))} />
              </TableCell>
              <TableCell><Stack direction="row">
                <IconButton size="small" aria-label={'Edit ' + goal.name} onClick={() => setDialog({ item })}><EditOutlined fontSize="small" /></IconButton>
                <IconButton size="small" aria-label={'Delete ' + goal.name} onClick={() => setRemoval(item)}><DeleteOutline fontSize="small" /></IconButton>
              </Stack></TableCell>
            </TableRow>;
          }} />
      </RemoteState>
    </Panel>
    <Box sx={{ mt: 2 }}><SavingsSuggestion /></Box>
    <Box sx={{ mt: 2 }}><Simulator goals={goals.items} /></Box>
    {dialog && <GoalForm item={dialog.item} onClose={() => setDialog(null)} onDone={refresh} />}
    {removal && <DeleteDialog title={'Delete ' + removal.goal.name + '?'} description="The goal and its plan will be removed."
      onClose={() => setRemoval(null)} onDelete={async () => {
        await api('/goals/' + removal.goal.id, { method: 'DELETE' });
        if (page > 0 && remote.data.items.length === 1) setPage(page - 1);
        refresh();
      }} />}
  </>;
}
