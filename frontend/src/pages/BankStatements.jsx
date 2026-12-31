import { useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Box, Button, IconButton, InputAdornment, Stack, TableCell, TableRow, TextField, Typography } from '@mui/material';
import { AddOutlined, DeleteOutline, FileUploadOutlined, VisibilityOffOutlined, VisibilityOutlined } from '@mui/icons-material';
import { endpoint, useCatalog, useRemote, useSession } from '../api';
import { dateLabel, inr, label } from '../format';
import { statementCategoryMatcher, statementTransferClassifier } from '../statementTransfers';
import { DataTable, Field, numberOrNull, optionsFor, PageHeader, Panel, SelectField, setField, StatusChip } from '../ui';
import { AccountForm } from './Accounts';
import { ImportTemplates } from './ImportTemplates';
import { statementBalance, statementReversals } from '../statementChecks';
import { RuleForm } from './StatementRules';

const columnNames = {
  date: ['transaction date', 'txn date', 'value date', 'date', 'posting date', 'post date'],
  description: ['transaction remarks', 'transaction details', 'description', 'details', 'narration', 'particulars', 'remarks'],
  debit: ['debit', 'debit amount', 'withdrawal amount inr', 'withdrawal amount', 'withdrawal', 'withdrawals'],
  credit: ['credit', 'credit amount', 'deposit amount inr', 'deposit amount', 'deposit', 'deposits'],
  amount: ['amount', 'transaction amount', 'net amount'],
  direction: ['debit credit', 'dr cr', 'cr dr', 'direction', 'type'],
  reference: ['reference', 'ref no', 'cheque number', 'reference number', 'transaction id', 'utr'],
};
const initialSettings = { accountId: '', incomeCategoryId: '', expenseCategoryId: '' };
const sheetColumnLabels = {
  date: 'Transaction date', description: 'Details', debit: 'Debit / withdrawal', credit: 'Credit / deposit',
  amount: 'Signed amount', direction: 'Debit or credit indicator', reference: 'Bank reference',
};

function normalizedHeader(value) {
  return value.toLowerCase().trim().replace(/[^a-z0-9]+/g, ' ').trim();
}

function suggestedMapping(row) {
  const headers = row.cells.map(normalizedHeader);
  return Object.fromEntries(Object.entries(columnNames).flatMap(([field, choices]) => {
    const index = choices.map((choice) => headers.indexOf(choice)).find((candidate) => candidate >= 0);
    return index === undefined ? [] : [[field, String(index)]];
  }));
}

function ExcelMapping({ sheet, pending, onSheet, onMap }) {
  const [header, setHeader] = useState(() => sheet.rows.slice(0, 30).find((row) => {
    const choices = suggestedMapping(row);
    return choices.date !== undefined && choices.description !== undefined;
  }) || sheet.rows[0]);
  const [mapping, setMapping] = useState(() => suggestedMapping(header));
  const [mode, setMode] = useState(() => mapping.amount !== undefined && mapping.debit === undefined ? 'signed' : 'columns');
  const fields = [
    'date', 'description', ...(mode === 'columns' ? ['debit', 'credit'] : ['amount', 'direction']), 'reference',
  ];
  const choices = Array.from({ length: sheet.columns }, (_, index) => ({
    value: String(index), label: header.cells[index] || ('Column ' + (index + 1)),
  }));
  const headerChoices = sheet.rows.slice(0, 30).map((row) => ({
    value: String(row.number), label: 'Row ' + row.number + ' · ' + row.cells.filter(Boolean).join(' / ').slice(0, 105),
  }));

  function submit(event) {
    event.preventDefault();
    const columns = Object.fromEntries(fields.map((field) => [field, numberOrNull(mapping[field])]));
    onMap({ ...columns, rows: sheet.rows, header: header.number });
  }

  return <Panel title="Map Excel columns">
    <Stack component="form" onSubmit={submit} spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
      <Box className="form-grid">
        {sheet.sheets.length > 1 && <SelectField label="Worksheet" value={String(sheet.index)}
          options={sheet.sheets.map((name, index) => ({ value: String(index), label: name }))}
          onChange={(value) => onSheet(Number(value))} disabled={pending} />}
        <SelectField label="Header row" value={String(header.number)} options={headerChoices} disabled={pending}
          onChange={(value) => {
            const selected = sheet.rows.find((row) => row.number === Number(value));
            setHeader(selected);
            setMapping(suggestedMapping(selected));
          }} />
        <SelectField label="Amount layout" value={mode} onChange={setMode} disabled={pending} options={[
          { value: 'columns', label: 'Separate debit and credit columns' },
          { value: 'signed', label: 'One amount column with a sign or direction' },
        ]} />
        {fields.map((field) => <SelectField key={field} label={sheetColumnLabels[field]} options={choices}
          optional placeholder="Unmapped" required={field !== 'reference' && field !== 'direction'}
          value={mapping[field] ?? ''} disabled={pending}
          onChange={(value) => setMapping((previous) => ({ ...previous, [field]: value }))} />)}
      </Box>
      <ImportTemplates key={header.number} source="EXCEL" headers={header.cells} mapping={{ ...mapping, layout: mode }}
        disabled={pending} onLoad={({ layout, ...columns }) => { setMode(layout); setMapping(columns); }} />
      <Box><Button type="submit" variant="contained" disabled={pending}>Read mapped rows</Button></Box>
    </Stack>
  </Panel>;
}

function TransferRules({ rules, setRules, accounts, disabled }) {
  function update(index, patch) {
    setRules(rules.map((rule, position) => position === index ? { ...rule, ...patch } : rule));
  }
  return <Stack spacing={1.25}>
    <Typography variant="subtitle2">Match your other accounts</Typography>
    <Typography variant="body2" color="text.secondary">
      Saved numbers, UPI IDs and statement rules are applied automatically. Add a one-time match for another reference shown here.
    </Typography>
    {rules.map((rule, index) => <Stack key={index} direction={{ xs: 'column', sm: 'row' }} spacing={1}
      sx={{ alignItems: { sm: 'center' } }}>
      <SelectField label="Other account" value={rule.account} options={optionsFor(accounts)}
        disabled={disabled} required onChange={(account) => update(index, { account })} />
      <Field label="UPI ID or account reference" value={rule.text} disabled={disabled} required
        onChange={(text) => update(index, { text })} />
      <IconButton aria-label={'Remove account match ' + (index + 1)} disabled={disabled}
        onClick={() => setRules(rules.filter((_, position) => position !== index))}><DeleteOutline fontSize="small" /></IconButton>
    </Stack>)}
    <Box><Button startIcon={<AddOutlined />} disabled={disabled || !accounts.length}
      onClick={() => setRules([...rules, { account: '', text: '' }])}>Add account match</Button></Box>
  </Stack>;
}

function StatementReview({ rows, accounts, accountsUnavailable, categories, savedRules, rulesUnavailable,
  pending, onAccountAdded, onRulesChanged, onPreview }) {
  const [settings, setSettings] = useState(initialSettings);
  const [rules, setRules] = useState([]);
  const [edits, setEdits] = useState({});
  const [rowCategories, setRowCategories] = useState({});
  const [page, setPage] = useState(0);
  const [error, setError] = useState('');
  const [addingAccount, setAddingAccount] = useState(false);
  const [ruleDraft, setRuleDraft] = useState(null);
  const [addedAccounts, setAddedAccounts] = useState([]);
  const [opening, setOpening] = useState('');
  const [closing, setClosing] = useState('');
  const balance = useMemo(() => statementBalance(rows, opening, closing), [rows, opening, closing]);
  const reversals = useMemo(() => statementReversals(rows), [rows]);
  const reversedRows = useMemo(() => new Set(reversals.flat()), [reversals]);
  const availableAccounts = useMemo(() => [...accounts, ...addedAccounts.filter((added) => !accounts.some((account) => account.id === added.id))],
    [accounts, addedAccounts]);
  const otherAccounts = availableAccounts.filter((account) => String(account.id) !== String(settings.accountId));
  const incomeCategories = categories.filter((category) => category.type === 'INCOME');
  const expenseCategories = categories.filter((category) => category.type === 'EXPENSE');
  const savingsCategories = categories.filter((category) => category.type === 'SAVINGS');
  const savingsIds = useMemo(() => new Set(categories.filter((category) => category.type === 'SAVINGS').map((category) => category.id)), [categories]);
  const defaultSavings = savingsCategories.find((category) => category.name === 'Other savings')?.id;
  const incomeId = settings.incomeCategoryId || incomeCategories.find((category) => category.name === 'Other income')?.id;
  const expenseId = settings.expenseCategoryId || expenseCategories.find((category) => category.name === 'Other expenses')?.id;
  const activeRules = useMemo(() => savedRules.filter((rule) => !rule.sourceAccountId || String(rule.sourceAccountId) === String(settings.accountId)),
    [savedRules, settings.accountId]);
  const classify = useMemo(() => statementTransferClassifier(availableAccounts, rules, settings.accountId, activeRules),
    [availableAccounts, rules, settings.accountId, activeRules]);
  const matchCategory = useMemo(() => statementCategoryMatcher(activeRules, categories), [activeRules, categories]);
  const reviewed = useMemo(() => rows.map((row) => {
    const explicit = edits[row.number];
    const initialChoice = row.issue ? 'error' : (explicit ?? classify(row.description));
    const matches = ['cash', 'savings'].includes(initialChoice) ? matchCategory(row.description, row.amount) : [];
    const suggestions = explicit ? matches.filter((category) => savingsIds.has(category) === (explicit === 'savings')) : matches;
    const choice = initialChoice === 'cash' && !explicit && suggestions.length === 1 && savingsIds.has(suggestions[0])
      ? 'savings' : initialChoice;
    const categoryConflict = suggestions.length > 1 && !Object.hasOwn(rowCategories, row.number);
    const suggested = categoryConflict ? 'review' : suggestions.length === 1 ? suggestions[0] : choice === 'savings' ? defaultSavings ?? '' : '';
    const category = rowCategories[row.number] ?? suggested;
    const rule = activeRules.find((candidate) => (candidate.accountId
      ? String(candidate.accountId) === choice : candidate.categoryId === category)
      && (row.description ?? '').toLowerCase().replace(/\s+/g, ' ').includes(candidate.matchText));
    return { ...row, choice, category, categoryConflict, reason: rule?.matchText };
  }), [rows, classify, edits, matchCategory, rowCategories, savingsIds, defaultSavings, activeRules]);

  function submit(event) {
    event.preventDefault();
    if (accountsUnavailable || rulesUnavailable) return;
    setError('');
    if (!settings.accountId) {
      setError('Select the bank account this statement belongs to.');
      return;
    }
    if (rules.some((rule) => rule.text.trim().length < 4 || /^\d{1,7}$/.test(rule.text.trim()))) {
      setError('Use the identifier as printed in the statement, such as an exact UPI ID or a masked account number.');
      return;
    }
    if (reviewed.some((row) => row.choice === 'review')) {
      setError('Choose the other account or mark each ambiguous row as income or expense.');
      return;
    }
    if (reviewed.some((row) => row.categoryConflict)) {
      setError('Choose a category for each row that matches multiple category rules.');
      return;
    }
    const selected = reviewed.filter((row) => row.choice !== 'skip');
    if (!selected.some((row) => row.choice !== 'error')) {
      setError('Select at least one readable transaction.');
      return;
    }
    onPreview({
      accountId: settings.accountId,
      incomeCategoryId: incomeId ?? null,
      expenseCategoryId: expenseId ?? null,
      rows: selected.map(({ number, date, description, amount, reference, issue, choice, category }) => ({
        number, date, description, amount, reference, issue,
        otherAccountId: ['cash', 'savings', 'error'].includes(choice) ? null : numberOrNull(choice),
        categoryId: ['cash', 'savings'].includes(choice) ? numberOrNull(category) : null,
        type: choice === 'savings' ? 'SAVINGS' : null,
      })),
    });
  }

  function accountSaved(account) {
    setAddedAccounts((previous) => [...previous, account]);
    setSettings((previous) => previous.accountId ? previous : { ...previous, accountId: account.id });
    setError('');
    onAccountAdded();
  }

  return <Panel title="Review statement transactions">
    <Stack component="form" onSubmit={submit} spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
      {error && <Alert severity="error">{error}</Alert>}
      {!accountsUnavailable && !availableAccounts.length && <Alert severity="info">Add the bank account this statement belongs to before saving its transactions.</Alert>}
      <Box className="form-grid">
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
          <SelectField label="Statement account" value={settings.accountId} options={optionsFor(availableAccounts)}
            disabled={pending || !availableAccounts.length} required
            onChange={(accountId) => { setSettings({ ...settings, accountId }); setRules([]); setEdits({}); }} />
          <Button type="button" variant="outlined" startIcon={<AddOutlined />} sx={{ flexShrink: 0 }}
            onClick={() => setAddingAccount(true)} disabled={pending}>Add account</Button>
        </Stack>
        <SelectField label="Income category" value={incomeId} options={optionsFor(incomeCategories)} disabled={pending}
          onChange={setField(setSettings, 'incomeCategoryId')} />
        <SelectField label="Expense category" value={expenseId} options={optionsFor(expenseCategories)} disabled={pending}
          onChange={setField(setSettings, 'expenseCategoryId')} />
      </Box>
      {settings.accountId !== '' && <TransferRules rules={rules} setRules={setRules} accounts={otherAccounts} disabled={pending} />}
      <Box className="form-grid">
        <Field label="Statement opening balance" value={opening} onChange={setOpening} />
        <Field label="Statement closing balance" value={closing} onChange={setClosing} />
      </Box>
      {balance && <Alert severity={balance.balanced ? 'success' : 'warning'}>
        {balance.balanced ? 'Statement balances reconcile.' : `Calculated closing balance ${inr(balance.expected)}. Difference ${inr(balance.difference)}.`}
        {!!balance.unreadable && ` ${balance.unreadable} rows could not be included in the check.`}
      </Alert>}
      {!!reversals.length && <Alert severity="info" action={<Button color="inherit" size="small" disabled={pending}
        onClick={() => setEdits((previous) => ({ ...previous, ...Object.fromEntries([...reversedRows].map((row) => [row, 'skip'])) }))}>
        Skip reversed pairs
      </Button>}>{reversals.length} reversal {reversals.length === 1 ? 'pair has' : 'pairs have'} a matching reference and amount.</Alert>}
      <DataTable columns={['Row', 'Date', 'Statement details', 'Amount', 'Classification', 'Category']}
        rows={reviewed.slice(page * 25, (page + 1) * 25)} page={{ page, total: reviewed.length }} onPage={setPage}
        empty="No statement transactions"
        render={(row) => <TableRow key={row.number}>
          <TableCell>{row.number}{row.page ? ' · p' + row.page : ''}</TableCell>
          <TableCell>{dateLabel(row.date)}</TableCell>
          <TableCell sx={{ whiteSpace: 'normal', overflowWrap: 'anywhere', minWidth: 150, maxWidth: 300 }}>
            {row.description || '—'}
            {reversedRows.has(row.number) && <Typography variant="caption" display="block" color="text.secondary">Reversal pair</Typography>}
            {row.reason && <Typography variant="caption" display="block" color="text.secondary">Rule · {row.reason}</Typography>}
            {!row.issue && settings.accountId && !row.categoryConflict && (/^\d+$/.test(row.choice)
              || (['cash', 'savings'].includes(row.choice) && row.category)) && <Button size="small"
              disabled={pending} onClick={() => setRuleDraft({ sourceAccountId: Number(settings.accountId),
                accountId: /^\d+$/.test(row.choice) ? Number(row.choice) : null, categoryId: numberOrNull(row.category) })}>Save as rule</Button>}
          </TableCell>
          <TableCell>{inr(row.amount)}</TableCell>
          <TableCell sx={{ minWidth: 200 }}>{row.issue
            ? <Typography variant="body2" color="error.main">{row.issue}</Typography>
            : <SelectField label={'Classification for row ' + row.number} value={row.choice} disabled={pending}
              options={[
                { value: 'cash', label: Number(row.amount) < 0 ? 'Expense' : 'Income' },
                ...(Number(row.amount) < 0 ? [{ value: 'savings', label: 'Savings contribution' }] : []),
                ...otherAccounts.map((account) => ({ value: String(account.id), label: 'Self-transfer · ' + account.name })),
                ...(row.choice === 'review' ? [{ value: 'review', label: 'Choose a matching account' }] : []),
                { value: 'skip', label: 'Skip row' },
              ]} onChange={(choice) => {
                setEdits({ ...edits, [row.number]: choice });
                setRowCategories((previous) => {
                  const remaining = { ...previous };
                  delete remaining[row.number];
                  return remaining;
                });
              }} />}</TableCell>
          <TableCell sx={{ minWidth: 145 }}>{['cash', 'savings'].includes(row.choice) ? <SelectField label={'Category for row ' + row.number}
            value={row.category} disabled={pending} optional={row.choice === 'cash'} placeholder="Use default"
            error={row.categoryConflict} helperText={row.categoryConflict ? 'Multiple category rules match' : undefined}
            options={[
              ...(row.categoryConflict ? [{ value: 'review', label: 'Choose a category' }] : []),
              ...optionsFor(row.choice === 'savings' ? savingsCategories : Number(row.amount) < 0 ? expenseCategories : incomeCategories),
            ]}
            onChange={(value) => setRowCategories({ ...rowCategories, [row.number]: value })} /> : '—'}</TableCell>
        </TableRow>} />
      <Box><Button type="submit" variant="contained" disabled={pending || accountsUnavailable || rulesUnavailable || !settings.accountId}>Preview import</Button></Box>
    </Stack>
    {addingAccount && <AccountForm onClose={() => setAddingAccount(false)} onDone={accountSaved} />}
    {ruleDraft && <RuleForm initial={ruleDraft} accounts={availableAccounts} categories={categories}
      onClose={() => setRuleDraft(null)} onDone={onRulesChanged} />}
  </Panel>;
}

function ImportResult({ preview, committed, pending, onCommit, onBack }) {
  const [page, setPage] = useState(0);
  const counts = preview.rows.reduce((total, row) => ({ ...total, [row.state]: (total[row.state] || 0) + 1 }), {});
  const ready = counts.READY || 0;
  const reviewedRows = preview.rows.filter((row) => row.state === 'READY');
  const statementAccount = reviewedRows[0]?.transaction?.accountId ?? reviewedRows[0]?.statementTransfer?.statementAccount;
  const dates = reviewedRows.map((row) => row.transaction?.date ?? row.statementTransfer?.transfer.date).filter(Boolean).sort();
  const transactionsUrl = endpoint('/transactions', { accountId: statementAccount, from: dates[0], to: dates.at(-1) });
  return <Panel title="Confirm statement import" action={!committed && <Box className="actions">
    <Button onClick={onBack} disabled={pending}>Back to review</Button>
    <Button variant="contained" onClick={onCommit} disabled={pending || !ready}>Save to Transactions</Button>
  </Box>}>
    <Box sx={{ px: 2.5, pb: 2 }}>
      {committed ? <Alert severity="success">
        Saved {committed.importedRows} {committed.importedRows === 1 ? 'row' : 'rows'} to Transactions. {committed.duplicateRows} duplicates and {counts.ERROR || 0} unreadable rows were skipped.
      </Alert> : <Typography color="text.secondary">{ready} ready · {counts.DUPLICATE || 0} duplicates · {counts.ERROR || 0} with errors</Typography>}
      {committed && <Box className="actions" sx={{ mt: 1 }}>
        <Button component={Link} to={transactionsUrl} variant="contained">View statement transactions</Button>
        <Button component={Link} to="/">View spending and savings</Button>
      </Box>}
    </Box>
    <DataTable columns={['Row', 'Date', 'Description', 'Classification', 'Amount', 'Status', 'Details']}
      rows={preview.rows.slice(page * 25, (page + 1) * 25)} page={{ page, total: preview.rows.length }} onPage={setPage}
      empty="No statement rows" render={(row) => {
        const transfer = row.statementTransfer?.transfer;
        const entry = row.transaction || transfer;
        return <TableRow key={row.number}>
          <TableCell>{row.number}</TableCell>
          <TableCell>{dateLabel(entry?.date)}</TableCell>
          <TableCell sx={{ whiteSpace: 'normal', overflowWrap: 'anywhere', maxWidth: 300 }}>{entry?.description || '—'}</TableCell>
          <TableCell>{transfer ? 'Self-transfer' : entry ? label(entry.type) : '—'}</TableCell>
          <TableCell>{inr(entry?.amount)}</TableCell>
          <TableCell><StatusChip value={row.state} /></TableCell>
          <TableCell sx={{ whiteSpace: 'normal' }}>{row.message || '—'}</TableCell>
        </TableRow>;
      }} />
  </Panel>;
}

export function BankStatements() {
  const { api } = useSession();
  const accounts = useCatalog('/accounts');
  const categories = useCatalog('/categories');
  const ruleCatalog = useRemote('/imports/statement/rules', []);
  const [file, setFile] = useState(null);
  const passwordInput = useRef(null);
  const [showPassword, setShowPassword] = useState(false);
  const [sheet, setSheet] = useState(null);
  const [rows, setRows] = useState(null);
  const [preview, setPreview] = useState(null);
  const [committed, setCommitted] = useState(null);
  const [pending, setPending] = useState(false);
  const [jobStatus, setJobStatus] = useState('');
  const [error, setError] = useState('');

  function clearPassword() {
    if (passwordInput.current) passwordInput.current.value = '';
    setShowPassword(false);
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

  function read(sheetIndex = 0) {
    return run(async () => {
      const upload = new FormData();
      upload.append('file', file);
      const password = passwordInput.current.value;
      if (password) upload.append('password', password);
      const pdf = /\.pdf$/i.test(file.name);
      upload.append('format', pdf ? 'PDF' : 'EXCEL');
      upload.append('sheet', String(sheetIndex));
      let job = await api('/imports/statement/jobs', { method: 'POST', body: upload });
      const path = '/imports/statement/jobs/' + job.id;
      try {
        while (job.status === 'QUEUED' || job.status === 'READING') {
          setJobStatus(job.status === 'QUEUED' ? 'Queued' : 'Reading statement…');
          await new Promise((resolve) => setTimeout(resolve, 400));
          job = await api(path);
        }
      } finally {
        setJobStatus('');
      }
      if (job.status === 'READY' || job.status === 'FAILED') await api(path, { method: 'DELETE' }).catch(() => {});
      if (job.status !== 'READY') throw new Error(job.error || 'The statement could not be read. Try reading it again or use Excel or CSV.');
      const result = job.result;
      setSheet(pdf ? null : result);
      setRows(pdf ? result : null);
      if (pdf) clearPassword();
      setPreview(null);
      setCommitted(null);
    });
  }

  const observedError = error || accounts.error || categories.error || ruleCatalog.error;
  return <>
    <PageHeader title="Import bank statement" description="Review and classify a PDF or Excel statement before adding it to your ledger.">
      <Box className="actions">
        <Button component={Link} to="/imports/rules">Statement rules</Button>
        <Button component={Link} to="/imports">CSV imports</Button>
      </Box>
    </PageHeader>
    {observedError && <Alert severity="error" sx={{ mb: 2 }}>{observedError}</Alert>}
    <Stack spacing={2}>
      <Panel title="Choose a statement">
        <Stack component="form" onSubmit={(event) => { event.preventDefault(); read(); }} spacing={2} sx={{ px: 2.5, pb: 2.5 }}>
          <Box className="actions">
            <Button component="label" variant="outlined" startIcon={<FileUploadOutlined />} disabled={pending}>
              Choose PDF or Excel file
              <input type="file" accept=".pdf,.xls,.xlsx" hidden aria-label="Statement file" onChange={(event) => {
                setFile(event.target.files?.[0] || null);
                clearPassword();
                setSheet(null);
                setRows(null);
                setPreview(null);
                setCommitted(null);
                setError('');
              }} />
            </Button>
            {file && <Typography variant="body2" sx={{ overflowWrap: 'anywhere' }}>{file.name}</Typography>}
          </Box>
          <TextField label="Statement password, if protected" size="small" inputRef={passwordInput}
            type={showPassword ? 'text' : 'password'} autoComplete="off" disabled={pending}
            slotProps={{ input: { endAdornment: <InputAdornment position="end">
              <IconButton type="button" edge="end" aria-label={showPassword ? 'Hide statement password' : 'Show statement password'}
                onClick={() => setShowPassword((visible) => !visible)}>
                {showPassword ? <VisibilityOffOutlined /> : <VisibilityOutlined />}
              </IconButton>
            </InputAdornment> } }} />
          <Typography variant="body2" color="text.secondary">Use a PDF with selectable text or an XLS or XLSX statement.</Typography>
          {jobStatus && <Typography variant="body2" role="status">{jobStatus}</Typography>}
          <Box><Button type="submit" variant="contained" disabled={!file || pending}>{pending ? 'Working…' : 'Read statement'}</Button></Box>
        </Stack>
      </Panel>
      {sheet && !rows && <ExcelMapping key={sheet.index} sheet={sheet} pending={pending} onSheet={read}
        onMap={(body) => run(async () => {
          setRows(await api('/imports/statement/map', { method: 'POST', body }));
          clearPassword();
        })} />}
      {rows && <Box hidden={Boolean(preview)}>
        <StatementReview rows={rows} accounts={accounts.items} categories={categories.items} pending={pending}
          accountsUnavailable={accounts.loading || Boolean(accounts.error)}
          savedRules={ruleCatalog.data} rulesUnavailable={ruleCatalog.loading || categories.loading || Boolean(ruleCatalog.error || categories.error)}
          onRulesChanged={ruleCatalog.refresh}
          onAccountAdded={accounts.refresh}
          onPreview={(body) => run(async () => setPreview(await api('/imports/statement/preview', { method: 'POST', body })))} />
      </Box>}
      {preview && <ImportResult preview={preview} committed={committed} pending={pending} onBack={() => setPreview(null)}
        onCommit={() => run(async () => setCommitted(await api('/imports/' + preview.batch.id + '/commit', { method: 'POST' })))} />}
    </Stack>
  </>;
}
