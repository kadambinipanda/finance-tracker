import { useId, useState } from 'react';
import {
  Alert, Box, Button, Checkbox, Dialog, DialogActions, DialogContent, DialogTitle,
  FormControlLabel, Stack, TableCell, TableRow, Typography,
} from '@mui/material';
import { useSession } from '../api';
import { dateLabel, inr } from '../format';
import { DataTable, Field, optionsFor, SelectField } from '../ui';

export function SelfTransferDialog({ entry, accounts, onClose, onDone }) {
  const title = useId();
  const { api } = useSession();
  const [otherAccountId, setOtherAccount] = useState('');
  const [bulk, setBulk] = useState(false);
  const [rememberMatch, setRememberMatch] = useState(false);
  const [matchText, setMatchText] = useState('');
  const [rows, setRows] = useState(null);
  const [selected, setSelected] = useState({});
  const [choices, setChoices] = useState({});
  const [page, setPage] = useState(0);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const accountNames = Object.fromEntries(accounts.map((account) => [account.id, account.name]));
  const otherAccounts = optionsFor(accounts.filter((account) => account.id !== entry.accountId));
  const outgoing = entry.type === 'EXPENSE';
  const fromName = accountNames[outgoing ? entry.accountId : otherAccountId];
  const toName = accountNames[outgoing ? otherAccountId : entry.accountId];
  const request = { transactionId: entry.id, otherAccountId: Number(otherAccountId), matchText: bulk ? matchText.trim() : null };

  function choiceFor(row) {
    if (row.action !== 'REVIEW') return { entry: row.counterpart, version: row.version };
    return row.alternatives.find((choice) => String(choice.entry.id) === choices[row.entry.id]);
  }

  const confirmation = (rows ?? []).flatMap((row) => {
    const choice = choiceFor(row);
    return selected[row.entry.id] && choice ? [{ id: row.entry.id, counterpartId: choice.entry?.id ?? null, version: choice.version }] : [];
  });

  async function submit(event) {
    event.preventDefault();
    setPending(true);
    setError('');
    try {
      if (rows) {
        const result = await api('/transactions/self-transfers', { method: 'POST', body: { request, entries: confirmation, rememberMatch: bulk && rememberMatch } });
        onDone(result.transfers);
      } else {
        const preview = await api('/transactions/self-transfers/preview', { method: 'POST', body: request });
        setRows(preview);
        setSelected(Object.fromEntries(preview.map((row) => [row.entry.id, row.action !== 'REVIEW'])));
        setChoices({});
        setPage(0);
      }
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  function back() {
    setRows(null);
    setError('');
  }

  return <Dialog open fullWidth maxWidth={rows ? 'md' : 'sm'} aria-labelledby={title} onClose={pending ? undefined : onClose}>
    <Box component="form" onSubmit={submit}>
      <DialogTitle id={title}>Reclassify as self-transfer</DialogTitle>
      <DialogContent sx={{ pt: '10px !important' }}>
        <Stack spacing={2}>
          {error && <Alert severity="error">{error}</Alert>}
          {rows ? <>
            <Typography variant="subtitle2">{fromName} to {toName}</Typography>
            <DataTable columns={['Include', 'Transaction', 'Amount', 'Other side']} empty="No matching transactions"
              rows={rows.slice(page * 25, (page + 1) * 25)} page={{ page, total: rows.length }} onPage={setPage}
              render={(row) => <TableRow key={row.entry.id}>
                <TableCell padding="checkbox"><Checkbox checked={Boolean(selected[row.entry.id] && choiceFor(row))}
                  disabled={pending || !choiceFor(row)} slotProps={{ input: { 'aria-label': 'Include transaction ' + row.entry.id } }}
                  onChange={(event) => {
                    const checked = event.target.checked;
                    setSelected((previous) => ({ ...previous, [row.entry.id]: checked }));
                  }} /></TableCell>
                <TableCell sx={{ whiteSpace: 'normal', minWidth: 130, maxWidth: 280, overflowWrap: 'anywhere' }}>
                  <Typography variant="subtitle2">{dateLabel(row.entry.date)}</Typography>
                  <Typography variant="body2">{row.entry.description}</Typography>
                </TableCell>
                <TableCell>{inr(row.entry.amount)}</TableCell>
                <TableCell sx={{ whiteSpace: 'normal', minWidth: 170, maxWidth: 320, overflowWrap: 'anywhere' }}>
                  <Typography variant="body2">{row.message}</Typography>
                  {row.counterpart && <Typography variant="caption" color="text.secondary">
                    {dateLabel(row.counterpart.date)} · {row.counterpart.description}
                  </Typography>}
                  {!!row.alternatives.length && <SelectField label="Matching entry" value={choices[row.entry.id] ?? ''}
                    disabled={pending} optional placeholder="Choose an entry" sx={{ mt: 0.75 }}
                    options={row.alternatives.map(({ entry: peer }) => ({ value: String(peer.id), label: dateLabel(peer.date) + ' · ' + peer.description }))}
                    onChange={(id) => {
                      setChoices((previous) => ({ ...previous, [row.entry.id]: id }));
                      setSelected((previous) => ({ ...previous, [row.entry.id]: Boolean(id) }));
                    }} />}
                </TableCell>
              </TableRow>} />
          </> : <>
            <Box>
              <Typography variant="subtitle2">{dateLabel(entry.date)} · {inr(entry.amount)}</Typography>
              <Typography variant="body2" sx={{ overflowWrap: 'anywhere' }}>{entry.description}</Typography>
            </Box>
            {!otherAccounts.length && <Alert severity="info">Add the other account under Accounts first.</Alert>}
            <SelectField label={outgoing ? 'To account' : 'From account'} value={otherAccountId} options={otherAccounts}
              onChange={setOtherAccount} disabled={pending || !otherAccounts.length} required />
            <FormControlLabel label="Apply to other transactions with matching details"
              control={<Checkbox checked={bulk} onChange={(event) => setBulk(event.target.checked)} disabled={pending} />} />
            {bulk && <>
              <Field label="Text to match" value={matchText} onChange={setMatchText} disabled={pending} required
                helperText="Paste the shared text from this description. The preview searches entries of the same type in this account." />
              <FormControlLabel label="Remember this text for the other account on future statement imports"
                control={<Checkbox checked={rememberMatch} onChange={(event) => setRememberMatch(event.target.checked)} disabled={pending} />} />
            </>}
          </>}
        </Stack>
      </DialogContent>
      <DialogActions sx={{ p: 2.5 }}>
        <Button onClick={onClose} disabled={pending}>Cancel</Button>
        {rows && <Button onClick={back} disabled={pending}>Back</Button>}
        <Button type="submit" variant="contained" disabled={pending || (rows ? !confirmation.length : !otherAccountId || (bulk && matchText.trim().length < 4))}>
          {pending ? 'Working…' : rows ? `Reclassify ${confirmation.length} ${confirmation.length === 1 ? 'transfer' : 'transfers'}` : 'Preview'}
        </Button>
      </DialogActions>
    </Box>
  </Dialog>;
}
