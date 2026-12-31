import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Box, Button, IconButton, Stack, TableCell, TableRow } from '@mui/material';
import { AddOutlined, DeleteOutline, EditOutlined } from '@mui/icons-material';
import { useCatalog, useRemote, useSession } from '../api';
import { DataTable, DeleteDialog, Field, FormDialog, numberOrNull, optionsFor, PageHeader, Panel, RemoteState, SelectField } from '../ui';
import { PastCategoryRulesDialog } from './PastCategoryRulesDialog';

const path = '/imports/statement/rules';
const categoryTypes = { INCOME: 'Income', EXPENSE: 'Expense', SAVINGS: 'Savings' };

export function RuleForm({ item, initial, accounts, categories, onClose, onDone }) {
  const { api } = useSession();
  const preset = item ?? initial;
  const [kind, setKind] = useState(preset?.accountId ? 'transfer' : categories.find(({ id }) => id === preset?.categoryId)?.type ?? 'EXPENSE');
  const [text, setText] = useState(preset?.matchText ?? '');
  const [account, setAccount] = useState(preset?.accountId ?? '');
  const [category, setCategory] = useState(preset?.categoryId ?? '');
  const [source, setSource] = useState(preset?.sourceAccountId ?? '');
  const transfer = kind === 'transfer';

  async function save() {
    await api(item ? path + '/' + item.id : path, {
      method: item ? 'PUT' : 'POST',
      body: { matchText: text, accountId: transfer ? numberOrNull(account) : null,
        categoryId: transfer ? null : numberOrNull(category), sourceAccountId: numberOrNull(source) },
    });
    onDone();
  }

  return <FormDialog title={item ? 'Edit statement rule' : 'New statement rule'} onClose={onClose} onSave={save}>
    <SelectField label="Classification" value={kind} onChange={(value) => { setKind(value); setCategory(''); }} options={[
      { value: 'INCOME', label: 'Income category' }, { value: 'EXPENSE', label: 'Expense category' },
      { value: 'SAVINGS', label: 'Savings contribution' },
      { value: 'transfer', label: 'Self-transfer' },
    ]} required />
    <Field label="Text to match" value={text} onChange={setText} required
      helperText={kind === 'INCOME' ? 'Use a consistent employer or interest description, such as Acme Payroll. Leave out changing reference numbers.'
        : 'Copy the part of the statement description that identifies the merchant or other account.'} />
    <SelectField label="Statement account" value={source} onChange={setSource} options={optionsFor(accounts)} optional placeholder="Any account" />
    {transfer ? <SelectField label="Other account" value={account} onChange={setAccount} options={optionsFor(accounts)} required />
      : <SelectField label={categoryTypes[kind] + ' category'} value={category}
        onChange={setCategory} options={optionsFor(categories.filter((item) => item.type === kind))} required />}
  </FormDialog>;
}

export function StatementRules() {
  const { api } = useSession();
  const remote = useRemote(path);
  const accounts = useCatalog('/accounts');
  const categories = useCatalog('/categories');
  const accountNames = Object.fromEntries(accounts.items.map((account) => [account.id, account.name]));
  const categoriesById = new Map(categories.items.map((category) => [category.id, category]));
  const categoryNames = Object.fromEntries(categories.items.map((category) => [category.id, category.name]));
  const [dialog, setDialog] = useState(null);
  const [applying, setApplying] = useState(false);
  const [remove, setRemove] = useState(null);
  const [page, setPage] = useState(0);
  const [adding, setAdding] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const rows = remote.data ?? [];
  const pastTypes = new Set(rows.flatMap(({ categoryId }) => {
    const type = categoriesById.get(categoryId)?.type;
    return type ? [type === 'INCOME' ? 'income' : 'expenses'] : [];
  }));
  const catalogsReady = !accounts.loading && !categories.loading && !accounts.error && !categories.error;

  async function addStarters() {
    setAdding(true);
    setError('');
    setNotice('');
    try {
      const result = await api(path + '/expense-starters', { method: 'POST' });
      setNotice(result.rulesAdded ? `Added ${result.rulesAdded} starter expense rules.` : 'Starter expense rules are up to date.');
      remote.refresh();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setAdding(false);
    }
  }

  async function deleteRule() {
    await api(path + '/' + remove.id, { method: 'DELETE' });
    if (page > 0 && rows.length === page * 25 + 1) setPage(page - 1);
    remote.refresh();
  }

  return <>
    <PageHeader title="Statement rules" description="Match PDF and Excel statement text to income, expenses, savings and self-transfers.">
      <Box className="actions">
        <Button component={Link} to="/imports/statement">Import statement</Button>
        <Button variant="outlined" onClick={addStarters} disabled={adding}>Add starter expense rules</Button>
        <Button variant="outlined" onClick={() => setApplying(true)} disabled={!catalogsReady || !pastTypes.size}>Apply to past imports</Button>
        <Button variant="contained" startIcon={<AddOutlined />} onClick={() => setDialog({})} disabled={!catalogsReady}>New rule</Button>
      </Box>
    </PageHeader>
    {(error || accounts.error || categories.error) && <Alert severity="error" sx={{ mb: 2 }}>{error || accounts.error || categories.error}</Alert>}
    {notice && <Alert severity="success" sx={{ mb: 2 }} onClose={() => setNotice('')}>{notice}</Alert>}
    <Panel>
      <RemoteState {...remote} hasData={Boolean(remote.data)}>
        <DataTable columns={['Text to match', 'Classification', 'Statement account', 'Actions']} empty="No statement rules yet"
          rows={rows.slice(page * 25, (page + 1) * 25)} page={{ page, total: rows.length }} onPage={setPage}
          render={(row) => <TableRow key={row.id}>
            <TableCell sx={{ whiteSpace: 'normal', overflowWrap: 'anywhere' }}>{row.matchText}</TableCell>
            <TableCell>{row.accountId ? 'Self-transfer · ' + (accountNames[row.accountId] ?? 'Account')
              : categoriesById.has(row.categoryId) ? categoryTypes[categoriesById.get(row.categoryId).type] + ' · ' + categoryNames[row.categoryId]
                : 'Category'}</TableCell>
            <TableCell>{row.sourceAccountId ? accountNames[row.sourceAccountId] : 'Any account'}</TableCell>
            <TableCell><Stack direction="row">
              <IconButton size="small" aria-label={'Edit rule ' + row.matchText} onClick={() => setDialog({ item: row })}
                disabled={!catalogsReady}><EditOutlined fontSize="small" /></IconButton>
              <IconButton size="small" aria-label={'Delete rule ' + row.matchText} onClick={() => setRemove(row)}><DeleteOutline fontSize="small" /></IconButton>
            </Stack></TableCell>
          </TableRow>} />
      </RemoteState>
    </Panel>
    {dialog && <RuleForm item={dialog.item} accounts={accounts.items} categories={categories.items}
      onClose={() => setDialog(null)} onDone={remote.refresh} />}
    {applying && <PastCategoryRulesDialog accountNames={accountNames} categoryNames={categoryNames} types={pastTypes}
      onClose={() => setApplying(false)} onDone={(count) => {
        setApplying(false);
        setNotice(`Updated ${count} ${count === 1 ? 'transaction' : 'transactions'}.`);
      }} />}
    {remove && <DeleteDialog title="Delete statement rule?" description={remove.matchText}
      onClose={() => setRemove(null)} onDelete={deleteRule} />}
  </>;
}
