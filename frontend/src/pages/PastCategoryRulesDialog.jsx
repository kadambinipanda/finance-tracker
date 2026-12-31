import { useId, useState } from 'react';
import {
  Alert, Box, Button, Checkbox, Dialog, DialogActions, DialogContent, DialogTitle,
  FormControlLabel, Stack, TableCell, TableRow, Typography,
} from '@mui/material';
import { endpoint, useRemote, useSession } from '../api';
import { dateLabel, inr } from '../format';
import { DataTable, RemoteState, SelectField } from '../ui';

const typeOptions = [{ value: 'expenses', label: 'Expenses' }, { value: 'income', label: 'Income' }];

export function PastCategoryRulesDialog({ accountNames, categoryNames, types, onClose, onDone }) {
  const options = typeOptions.filter(({ value }) => types.has(value));
  const [type, setType] = useState(options[0].value);
  return <PastCategoryReview key={type} {...{ accountNames, categoryNames, type, options, setType, onClose, onDone }} />;
}

function PastCategoryReview({ accountNames, categoryNames, type, options, setType, onClose, onDone }) {
  const title = useId();
  const { api } = useSession();
  const income = type === 'income';
  const path = '/imports/statement/rules/past-' + type;
  const [includeCategorized, setIncludeCategorized] = useState(false);
  const [selected, setSelected] = useState({});
  const [page, setPage] = useState(0);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const preview = useRemote(endpoint(path, { includeCategorized }));
  const rows = preview.data?.rows ?? [];
  const eligible = rows.filter(({ version }) => version);
  const isSelected = ({ expense }) => selected[expense.id] ?? expense.defaultCategory;
  const selections = eligible.filter(isSelected).map(({ expense, version }) => ({ id: expense.id, version }));

  function refresh() {
    setSelected({});
    setPage(0);
    setError('');
    preview.refresh();
  }

  async function apply(event) {
    event.preventDefault();
    if (pending || preview.loading || preview.error || error || !selections.length) return;
    setPending(true);
    try {
      const result = await api(path, { method: 'POST', body: { includeCategorized, selections } });
      onDone(result.updated);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  return <Dialog open fullWidth maxWidth="md" aria-labelledby={title} onClose={pending ? undefined : onClose}>
    <Box component="form" onSubmit={apply} sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
      <DialogTitle id={title}>Apply rules to past {type}</DialogTitle>
      <DialogContent sx={{ pt: '10px !important' }}>
        <Stack spacing={1.5}>
          {options.length > 1 && <SelectField label="Transaction type" value={type} onChange={setType} options={options} disabled={pending} />}
          <FormControlLabel label={`Include ${income ? 'income' : 'expenses'} already assigned to another category`}
            control={<Checkbox checked={includeCategorized} disabled={pending} onChange={(event) => {
              setIncludeCategorized(event.target.checked);
              setSelected({});
              setPage(0);
              setError('');
            }} />} />
          {error && <Alert severity="error" action={<Button color="inherit" size="small" onClick={refresh}>Refresh preview</Button>}>{error}</Alert>}
          <RemoteState {...preview} hasData={!preview.loading}>
            {preview.data?.hasMore && <Alert severity="info">Showing the first 5,000 matches. Preview again after applying these changes.</Alert>}
            {eligible.length > 0 && <Box className="actions">
              <Button size="small" disabled={pending} onClick={() => setSelected(Object.fromEntries(eligible.map(({ expense }) => [expense.id, true])))}>Select all matches</Button>
              <Button size="small" disabled={pending} onClick={() => setSelected(Object.fromEntries(eligible.map(({ expense }) => [expense.id, false])))}>Clear selection</Button>
            </Box>}
            <DataTable columns={['Include', 'Transaction', 'Amount', 'Current category', 'Suggested category']}
              rows={rows.slice(page * 25, (page + 1) * 25)} page={{ page, total: rows.length }} onPage={setPage}
              empty="No past imported transactions match a different category."
              render={(row) => <TableRow key={row.expense.id}>
                <TableCell padding="checkbox"><Checkbox checked={Boolean(row.version && isSelected(row))}
                  disabled={pending || !row.version} slotProps={{ input: { 'aria-label': 'Include transaction ' + row.expense.id } }}
                  onChange={(event) => {
                    const checked = event.target.checked;
                    setSelected((previous) => ({ ...previous, [row.expense.id]: checked }));
                  }} /></TableCell>
                <TableCell sx={{ whiteSpace: 'normal', minWidth: 130, maxWidth: 270, overflowWrap: 'anywhere' }}>
                  <Typography variant="subtitle2">{row.expense.description}</Typography>
                  <Typography variant="caption" color="text.secondary">{dateLabel(row.expense.date)} · {accountNames[row.expense.accountId] ?? 'Account'}</Typography>
                </TableCell>
                <TableCell>{inr(row.expense.amount)}</TableCell>
                <TableCell>{categoryNames[row.expense.currentCategoryId] ?? 'Category'}</TableCell>
                <TableCell>{row.expense.suggestedCategoryId ? <>
                  {categoryNames[row.expense.suggestedCategoryId] ?? 'Category'}
                  {row.expense.suggestedType === 'SAVINGS' && <Typography variant="caption" color="text.secondary" display="block">Savings contribution</Typography>}
                </> : 'Multiple rules match'}</TableCell>
              </TableRow>} />
          </RemoteState>
        </Stack>
      </DialogContent>
      <DialogActions sx={{ p: 2.5 }}>
        <Button onClick={onClose} disabled={pending}>Cancel</Button>
        <Button type="submit" variant="contained" disabled={pending || preview.loading || Boolean(preview.error || error) || !selections.length}>
          {pending ? 'Applying…' : `Apply to ${selections.length} ${selections.length === 1 ? 'transaction' : 'transactions'}`}
        </Button>
      </DialogActions>
    </Box>
  </Dialog>;
}
