import { useState } from 'react';
import {
  Alert, Box, Button, Chip, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle,
  LinearProgress, MenuItem, Paper, Stack, Table, TableBody, TableCell, TableContainer,
  TableHead, TablePagination, TableRow, TextField, Typography,
} from '@mui/material';
import { InboxOutlined } from '@mui/icons-material';
import { label } from './format';

export function PageHeader({ title, description, children }) {
  return (
    <Stack className="page-header" direction={{ xs: 'column', sm: 'row' }} spacing={2}
      sx={{ justifyContent: 'space-between', alignItems: { xs: 'stretch', sm: 'center' } }}>
      <Box>
        <Typography variant="h1">{title}</Typography>
        {description && <Typography color="text.secondary" sx={{ mt: 0.65 }}>{description}</Typography>}
      </Box>
      {children}
    </Stack>
  );
}

export function Panel({ title, action, children, className = '' }) {
  return (
    <Paper className={'panel ' + className}>
      {title && <Stack className="panel-heading" direction="row" spacing={2} sx={{ alignItems: 'center', justifyContent: 'space-between' }}>
        <Typography variant="h2">{title}</Typography>
        {action}
      </Stack>}
      {children}
    </Paper>
  );
}

export function Empty({ title = 'Nothing here yet', detail, action }) {
  return (
    <Stack className="empty-state" spacing={1.25} sx={{ alignItems: 'center' }}>
      <Box className="empty-icon"><InboxOutlined fontSize="small" /></Box>
      <Typography variant="subtitle2">{title}</Typography>
      {detail && <Typography variant="body2" color="text.secondary">{detail}</Typography>}
      {action}
    </Stack>
  );
}

export function RemoteState({ loading, error, children, hasData = true }) {
  if (error) return <Alert severity="error">{error}</Alert>;
  if (loading && !hasData) return <Box sx={{ display: 'grid', placeItems: 'center', minHeight: 180 }}><CircularProgress size={26} /></Box>;
  return <>{loading && <LinearProgress aria-label="Loading" sx={{ mb: 1 }} />}{children}</>;
}

export function DataTable({ columns, rows, render, empty, page, onPage, size = 25 }) {
  return (
    <>
      {rows.length ? <TableContainer>
        <Table size="small">
          <TableHead><TableRow>{columns.map((column) => <TableCell key={column}>{column}</TableCell>)}</TableRow></TableHead>
          <TableBody>{rows.map(render)}</TableBody>
        </Table>
      </TableContainer> : <Empty title={empty} />}
      {page && onPage && <TablePagination component="div" count={page.total} page={page.page}
        rowsPerPage={size} rowsPerPageOptions={[]} onPageChange={(_, index) => onPage(index)} />}
    </>
  );
}

export function StatusChip({ value }) {
  const status = value === 'OVER' || value === 'ERROR' || value === 'BEHIND' ? 'error'
    : value === 'NEAR_LIMIT' || value === 'DUPLICATE' || value === 'PAUSED' ? 'warning'
      : value === 'ON_TRACK' || value === 'READY' || value === 'COMPLETED' ? 'success' : 'default';
  return <Chip size="small" label={label(value)} color={status} variant="outlined" />;
}

export function SelectField({ options, value = '', onChange, optional, placeholder = 'All', ...props }) {
  return (
    <TextField select value={value ?? ''} onChange={(event) => onChange(event.target.value)} size="small" {...props}>
      {optional && <MenuItem value="">{placeholder}</MenuItem>}
      {options.map((option) => {
        const item = typeof option === 'object' ? option : { value: option, label: label(option) };
        return <MenuItem key={item.value} value={item.value}>{item.label}</MenuItem>;
      })}
    </TextField>
  );
}

export function Field({ value = '', onChange, type = 'text', ...props }) {
  const dated = type === 'date' || type === 'month';
  return <TextField size="small" value={value ?? ''} type={type} onChange={(event) => onChange(event.target.value)}
    slotProps={dated ? { inputLabel: { shrink: true } } : undefined} {...props} />;
}

export function FormDialog({ title, onClose, onSave, submit = 'Save', children, maxWidth = 'sm' }) {
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  async function save(event) {
    event.preventDefault();
    setError('');
    setSaving(true);
    try {
      await onSave();
      onClose();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setSaving(false);
    }
  }
  return (
    <Dialog open onClose={saving ? undefined : onClose} fullWidth maxWidth={maxWidth}>
      <Box component="form" onSubmit={save}>
        <DialogTitle>{title}</DialogTitle>
        <DialogContent sx={{ pt: '10px !important' }}>
          <Stack spacing={2}>
            {error && <Alert severity="error">{error}</Alert>}
            {children}
          </Stack>
        </DialogContent>
        <DialogActions sx={{ p: 2.5 }}>
          <Button onClick={onClose} disabled={saving}>Cancel</Button>
          <Button variant="contained" type="submit" disabled={saving}>{saving ? 'Saving…' : submit}</Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}

export function DeleteDialog({ title, description, onDelete, onClose }) {
  return <FormDialog title={title} onClose={onClose} onSave={onDelete} submit="Delete">
    <Typography color="text.secondary">{description}</Typography>
  </FormDialog>;
}

export const optionsFor = (items, name = 'name') => items.map((item) => ({ value: item.id, label: item[name] }));
export const numberOrNull = (value) => value === '' || value == null ? null : Number(value);
export const setField = (set, key) => (value) => set((current) => ({ ...current, [key]: value }));
