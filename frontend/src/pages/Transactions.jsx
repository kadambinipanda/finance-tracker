import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { Alert, Box, Button, IconButton, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { AddOutlined, DeleteOutline, EditOutlined, SwapHorizOutlined } from '@mui/icons-material';
import { endpoint, useCatalog, useRemote, useSession } from '../api';
import { dateLabel, inr, label, today } from '../format';
import { SelfTransferDialog } from './SelfTransferDialog';
import {
  DataTable, DeleteDialog, Field, FormDialog, numberOrNull, optionsFor, PageHeader,
  Panel, RemoteState, SelectField, setField,
} from '../ui';

const cashTypes = ['INCOME', 'EXPENSE', 'SAVINGS'];
const entryTypes = [...cashTypes, 'TRANSFER_OUT', 'TRANSFER_IN'];
const blank = { accountId: '', categoryId: '', type: 'EXPENSE', amount: '', date: '', description: '', merchant: '', notes: '' };

function CategoryForm({ categories, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState({ name: '', type: 'EXPENSE', parentId: '' });
  async function save() {
    await api('/categories', { method: 'POST', body: { ...form, parentId: numberOrNull(form.parentId) } });
    onDone();
  }
  return <FormDialog title="New category" onClose={onClose} onSave={save}>
    <Field label="Name" value={form.name} onChange={setField(setForm, 'name')} autoFocus required />
    <SelectField label="Type" options={cashTypes} value={form.type}
      onChange={(type) => setForm({ ...form, type, parentId: '' })} required />
    <SelectField label="Parent category" optional placeholder="No parent" value={form.parentId}
      options={optionsFor(categories.filter((item) => item.type === form.type))} onChange={setField(setForm, 'parentId')} />
  </FormDialog>;
}

function TransactionForm({ item, transfer, accounts, categories, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState(item || { ...blank, date: today(), fromAccountId: '', toAccountId: '' });
  const accountChoice = optionsFor(accounts);
  async function save() {
    const { date, description, amount, notes } = form;
    const path = transfer ? '/transactions/transfers' : '/transactions';
    const id = transfer ? item?.transferGroup : item?.id;
    const body = transfer
      ? { date, description, amount, notes, fromAccountId: Number(form.fromAccountId), toAccountId: Number(form.toAccountId) }
      : { date, description, amount, notes, type: form.type, merchant: form.merchant,
          accountId: Number(form.accountId), categoryId: Number(form.categoryId) };
    await api(id ? path + '/' + id : path, { method: id ? 'PUT' : 'POST', body });
    onDone();
  }
  return <FormDialog title={(item ? 'Edit ' : 'New ') + (transfer ? 'transfer' : 'transaction')} onClose={onClose} onSave={save}>
    <Box className="form-grid">
      {transfer ? <>
        <SelectField label="From account" options={accountChoice} value={form.fromAccountId} onChange={setField(setForm, 'fromAccountId')} required />
        <SelectField label="To account" options={accountChoice.filter((choice) => choice.value !== form.fromAccountId)}
          value={form.toAccountId} onChange={setField(setForm, 'toAccountId')} required />
      </> : <>
        <SelectField label="Type" options={cashTypes} value={form.type}
          onChange={(type) => setForm({ ...form, type, categoryId: '' })} required />
        <SelectField label="Account" options={accountChoice} value={form.accountId} onChange={setField(setForm, 'accountId')} required />
        <SelectField label="Category" options={optionsFor(categories.filter((item) => item.type === form.type))}
          value={form.categoryId} onChange={setField(setForm, 'categoryId')} required />
      </>}
      <Field label="Amount (INR)" value={form.amount} onChange={setField(setForm, 'amount')} required />
      <Field label="Date" type="date" value={form.date} onChange={setField(setForm, 'date')} required />
      {!transfer && <Field label="Merchant" value={form.merchant} onChange={setField(setForm, 'merchant')} />}
    </Box>
    <Field label="Description" value={form.description} onChange={setField(setForm, 'description')} required />
    <Field label="Notes" value={form.notes} onChange={setField(setForm, 'notes')} multiline minRows={2} />
  </FormDialog>;
}

export function Transactions() {
  const { api } = useSession();
  const [searchParams, setSearch] = useSearchParams();
  const [filters, setFilters] = useState(() => ({
    accountId: searchParams.get('accountId') ?? '',
    from: searchParams.get('from') ?? '',
    to: searchParams.get('to') ?? '',
  }));
  const [page, setPage] = useState(0);
  const [dialog, setDialog] = useState(null);
  const [removal, setRemoval] = useState(null);
  const [actionError, setActionError] = useState('');
  const [transferNotice, setTransferNotice] = useState('');
  const accounts = useCatalog('/accounts');
  const categories = useCatalog('/categories');
  const remote = useRemote(endpoint('/transactions', { ...filters, page }));
  const accountNames = Object.fromEntries(accounts.items.map((account) => [account.id, account.name]));
  const categoryNames = Object.fromEntries(categories.items.map((category) => [category.id, category.name]));

  useEffect(() => {
    if (searchParams.get('new') === '1') {
      setDialog({ type: 'transaction' });
      setSearch({}, { replace: true });
    }
  }, [searchParams, setSearch]);

  function filter(key, value) {
    setPage(0);
    setFilters((current) => ({ ...current, [key]: value }));
  }
  async function edit(item) {
    setActionError('');
    if (!item.transferGroup) {
      setDialog({ type: 'transaction', item });
      return;
    }
    try {
      const pair = await api('/transactions/transfers/' + item.transferGroup);
      setDialog({ type: 'transfer', item: { ...item,
        fromAccountId: pair.find((entry) => entry.type === 'TRANSFER_OUT').accountId,
        toAccountId: pair.find((entry) => entry.type === 'TRANSFER_IN').accountId,
      } });
    } catch (failure) {
      setActionError(failure.message);
    }
  }
  async function remove() {
    await api('/transactions/' + removal.id, { method: 'DELETE' });
    if (page > 0 && remote.data.items.length === 1) setPage(page - 1);
    else remote.refresh();
  }
  return <>
    <PageHeader title="Transactions" description="Record movements and review your cash activity.">
      <Box className="actions">
        <Button component={Link} to="/imports/statement" variant="outlined">Import statement</Button>
        <Button variant="outlined" onClick={() => setDialog({ type: 'category' })}>New category</Button>
        <Button variant="outlined" startIcon={<SwapHorizOutlined />} onClick={() => setDialog({ type: 'transfer' })}>Transfer</Button>
        <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog({ type: 'transaction' })}>New transaction</Button>
      </Box>
    </PageHeader>
    {(actionError || accounts.error || categories.error) && <Alert severity="error" sx={{ mb: 2 }}>{actionError || accounts.error || categories.error}</Alert>}
    {transferNotice && <Alert severity="success" onClose={() => setTransferNotice('')} sx={{ mb: 2 }}>{transferNotice}</Alert>}
    <Panel>
      <Box className="filter-grid">
        <Field label="Search activity" value={filters.search} onChange={(value) => filter('search', value)} />
        <SelectField label="Account" optional value={filters.accountId} options={optionsFor(accounts.items)}
          onChange={(value) => filter('accountId', value)} />
        <SelectField label="Category" optional value={filters.categoryId} options={optionsFor(categories.items)}
          onChange={(value) => filter('categoryId', value)} />
        <SelectField label="Type" optional value={filters.type} options={entryTypes} onChange={(value) => filter('type', value)} />
        <Field type="date" label="From" value={filters.from} onChange={(value) => filter('from', value)} />
        <Field type="date" label="To" value={filters.to} onChange={(value) => filter('to', value)} />
      </Box>
      <RemoteState {...remote} hasData={Boolean(remote.data)}>
        <DataTable columns={['Date', 'Description', 'Account', 'Category', 'Type', 'Amount', 'Actions']}
          rows={remote.data?.items || []} page={remote.data} onPage={setPage} empty="No matching transactions"
          render={(item) => <TableRow key={item.id}>
            <TableCell>{dateLabel(item.date)}</TableCell>
            <TableCell><Typography variant="subtitle2">{item.description}</Typography></TableCell>
            <TableCell>{accountNames[item.accountId] || '—'}</TableCell>
            <TableCell>{categoryNames[item.categoryId] || '—'}</TableCell>
            <TableCell>{label(item.type)}</TableCell>
            <TableCell sx={{ color: item.type === 'INCOME' || item.type === 'TRANSFER_IN' ? 'success.main' : 'text.primary', fontWeight: 700 }}>
              {item.type === 'INCOME' || item.type === 'TRANSFER_IN' ? '+' : '−'}{inr(item.amount)}
            </TableCell>
            <TableCell><Stack direction="row">
              {['INCOME', 'EXPENSE'].includes(item.type) && <IconButton size="small" title="Reclassify as self-transfer"
                aria-label={'Reclassify as self-transfer: ' + item.description}
                onClick={() => setDialog({ type: 'reclassify', item })}><SwapHorizOutlined fontSize="small" /></IconButton>}
              <IconButton size="small" aria-label={'Edit ' + item.description} onClick={() => edit(item)}><EditOutlined fontSize="small" /></IconButton>
              <IconButton size="small" aria-label={'Delete ' + item.description} onClick={() => setRemoval(item)}><DeleteOutline fontSize="small" /></IconButton>
            </Stack></TableCell>
          </TableRow>} />
      </RemoteState>
    </Panel>
    {dialog?.type === 'category' && <CategoryForm categories={categories.items} onClose={() => setDialog(null)} onDone={categories.refresh} />}
    {dialog?.type === 'reclassify' && <SelfTransferDialog entry={dialog.item} accounts={accounts.items}
      onClose={() => setDialog(null)} onDone={(count) => {
        setDialog(null);
        setTransferNotice(`Reclassified ${count} ${count === 1 ? 'self-transfer' : 'self-transfers'}.`);
        if (page > 0) setPage(0);
        else remote.refresh();
      }} />}
    {dialog && ['transaction', 'transfer'].includes(dialog.type) && <TransactionForm item={dialog.item} transfer={dialog.type === 'transfer'}
      accounts={accounts.items} categories={categories.items} onClose={() => setDialog(null)} onDone={remote.refresh} />}
    {removal && <DeleteDialog title={'Delete ' + removal.description + '?'} onClose={() => setRemoval(null)}
      description={removal.transferGroup ? 'Both entries for this transfer will be deleted.' : 'The transaction will be removed from your account balance.'}
      onDelete={remove} />}
  </>;
}
