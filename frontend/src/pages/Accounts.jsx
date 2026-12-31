import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Button, IconButton, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { AddOutlined, DeleteOutline, EditOutlined } from '@mui/icons-material';
import { endpoint, useRemote, useSession } from '../api';
import { inr, label } from '../format';
import { DataTable, DeleteDialog, Field, FormDialog, PageHeader, Panel, RemoteState, SelectField, setField } from '../ui';

const types = ['BANK', 'CASH', 'CREDIT_CARD', 'WALLET'];
const identifiers = (value) => value.split('\n').map((id) => id.trim()).filter(Boolean);

export function AccountForm({ account, onClose, onDone }) {
  const { api } = useSession();
  const [form, setForm] = useState(() => ({
    ...(account || { name: '', type: 'BANK', openingBalance: '0' }),
    upiIds: (account?.upiIds ?? []).join('\n'),
    accountNumbers: (account?.accountNumbers ?? []).join('\n'),
  }));
  async function save() {
    const { name, type, openingBalance } = form;
    const upiIds = identifiers(form.upiIds);
    const accountNumbers = identifiers(form.accountNumbers);
    const saved = await api(account ? '/accounts/' + account.id : '/accounts',
      { method: account ? 'PUT' : 'POST', body: { name, type, openingBalance, upiIds, accountNumbers } });
    onDone(saved);
  }
  return <FormDialog title={account ? 'Edit account' : 'New account'} onClose={onClose} onSave={save}>
    <Field label="Name" value={form.name} onChange={setField(setForm, 'name')} autoFocus required />
    <SelectField label="Account type" value={form.type} options={types} onChange={setField(setForm, 'type')} required />
    <Field label="Opening balance (INR)" value={form.openingBalance} onChange={setField(setForm, 'openingBalance')}
      helperText="Use a negative balance for money you owe." required />
    <Field label="Account numbers" value={form.accountNumbers} onChange={setField(setForm, 'accountNumbers')}
      multiline minRows={2} autoComplete="off" helperText="One per line. Use the full number or the masked version shown on the statement, such as XXXX1234." />
    <Field label="UPI IDs" value={form.upiIds} onChange={setField(setForm, 'upiIds')} multiline minRows={2}
      autoComplete="off" helperText="Optional. Enter one ID per line, such as name@bank." />
  </FormDialog>;
}

export function Accounts() {
  const { api } = useSession();
  const [page, setPage] = useState(0);
  const [dialog, setDialog] = useState(null);
  const [removal, setRemoval] = useState(null);
  const remote = useRemote(endpoint('/accounts', { page }));
  const close = () => setDialog(null);
  async function remove() {
    await api('/accounts/' + removal.id, { method: 'DELETE' });
    if (page > 0 && remote.data.items.length === 1) setPage(page - 1);
    else remote.refresh();
  }
  return <>
    <PageHeader title="Accounts" description="Manage the accounts and balances in your cash ledger.">
      <Stack direction="row" spacing={1}>
        <Button component={Link} to="/imports/rules">Statement rules</Button>
        <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog({})}>New account</Button>
      </Stack>
    </PageHeader>
    <Panel>
      <RemoteState {...remote} hasData={Boolean(remote.data)}>
        <DataTable columns={['Account', 'Type', 'Opening balance', 'Current balance', 'Actions']}
          rows={remote.data?.items || []} page={remote.data} onPage={setPage} empty="No accounts yet"
          render={(account) => <TableRow key={account.id}>
            <TableCell><Typography variant="subtitle2">{account.name}</Typography></TableCell>
            <TableCell>{label(account.type)}</TableCell>
            <TableCell>{inr(account.openingBalance)}</TableCell>
            <TableCell><strong>{inr(account.currentBalance)}</strong></TableCell>
            <TableCell><Stack direction="row">
              <IconButton size="small" aria-label={'Edit ' + account.name} onClick={() => setDialog({ account })}><EditOutlined fontSize="small" /></IconButton>
              <IconButton size="small" aria-label={'Delete ' + account.name} onClick={() => setRemoval(account)}><DeleteOutline fontSize="small" /></IconButton>
            </Stack></TableCell>
          </TableRow>} />
      </RemoteState>
    </Panel>
    {dialog && <AccountForm account={dialog.account} onClose={close} onDone={remote.refresh} />}
    {removal && <DeleteDialog title={'Delete ' + removal.name + '?'} description="The account will be removed from your ledger."
      onDelete={remove} onClose={() => setRemoval(null)} />}
  </>;
}
