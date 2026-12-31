import { useState } from 'react';
import { Alert, Box, Button, IconButton, LinearProgress, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { AddOutlined, DeleteOutline, EditOutlined } from '@mui/icons-material';
import { endpoint, useCatalog, useRemote, useSession } from '../api';
import { inr, thisMonth } from '../format';
import {
  DataTable, DeleteDialog, Field, FormDialog, optionsFor, PageHeader, Panel, RemoteState, SelectField, setField, StatusChip,
} from '../ui';

function BudgetForm({ item, month, categories, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState({ categoryId: item?.categoryId || '', month, limitAmount: item?.limitAmount || '' });
  async function save() {
    await api(item ? '/budgets/' + item.id : '/budgets', { method: item ? 'PUT' : 'POST',
      body: { ...form, categoryId: Number(form.categoryId) } });
    onDone(form.month);
  }
  return <FormDialog title={item ? 'Edit budget' : 'New budget'} onClose={onClose} onSave={save}>
    <SelectField label="Expense category" options={optionsFor(categories)} value={form.categoryId}
      onChange={setField(setForm, 'categoryId')} required />
    <Field label="Budget month" type="month" value={form.month} onChange={setField(setForm, 'month')} required />
    <Field label="Limit (INR)" value={form.limitAmount} onChange={setField(setForm, 'limitAmount')} required />
  </FormDialog>;
}

export function Budgets() {
  const { api } = useSession();
  const [month, setMonth] = useState(thisMonth);
  const [dialog, setDialog] = useState(null);
  const [removal, setRemoval] = useState(null);
  const remote = useRemote(endpoint('/budgets/status', { month }));
  const categories = useCatalog('/categories');
  function saved(value) {
    if (value !== month) setMonth(value);
    else remote.refresh();
  }
  return <>
    <PageHeader title="Budgets" description="Set monthly spending limits by category.">
      <Box className="actions">
        <Box sx={{ width: 166 }}><Field type="month" label="Budget month" value={month} onChange={(value) => setMonth(value || thisMonth())} /></Box>
        <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog({})}>New budget</Button>
      </Box>
    </PageHeader>
    {categories.error && <Alert severity="error" sx={{ mb: 2 }}>{categories.error}</Alert>}
    <Panel>
      <RemoteState {...remote} hasData={Boolean(remote.data)}>
        <DataTable columns={['Category', 'Spent', 'Limit', 'Remaining', 'Status', 'Actions']}
          rows={remote.data || []} empty="No budgets for this month" render={(item) => <TableRow key={item.id}>
            <TableCell sx={{ minWidth: 175 }}>
              <Typography variant="subtitle2">{item.category}</Typography>
              <LinearProgress variant="determinate" value={Math.min(100, Number(item.spent) * 100 / Number(item.limitAmount))}
                color={item.status === 'OVER' ? 'error' : item.status === 'NEAR_LIMIT' ? 'warning' : 'primary'}
                sx={{ mt: 1, height: 5, borderRadius: 4 }} />
            </TableCell>
            <TableCell>{inr(item.spent)}</TableCell><TableCell>{inr(item.limitAmount)}</TableCell>
            <TableCell>{inr(item.remaining)}</TableCell><TableCell><StatusChip value={item.status} /></TableCell>
            <TableCell><Stack direction="row">
              <IconButton size="small" aria-label={'Edit ' + item.category + ' budget'} onClick={() => setDialog({ item })}><EditOutlined fontSize="small" /></IconButton>
              <IconButton size="small" aria-label={'Delete ' + item.category + ' budget'} onClick={() => setRemoval(item)}><DeleteOutline fontSize="small" /></IconButton>
            </Stack></TableCell>
          </TableRow>} />
      </RemoteState>
    </Panel>
    {dialog && <BudgetForm item={dialog.item} month={month} categories={categories.items.filter((item) => item.type === 'EXPENSE')}
      onClose={() => setDialog(null)} onDone={saved} />}
    {removal && <DeleteDialog title={'Delete the ' + removal.category + ' budget?'} description="The monthly limit will be removed."
      onClose={() => setRemoval(null)} onDelete={async () => {
        await api('/budgets/' + removal.id, { method: 'DELETE' });
        remote.refresh();
      }} />}
  </>;
}
