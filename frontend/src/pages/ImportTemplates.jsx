import { useState } from 'react';
import { Alert, Button, Stack } from '@mui/material';
import { endpoint, useRemote, useSession } from '../api';
import { Field, SelectField } from '../ui';

const path = '/imports/templates';
const headerKey = (headers) => JSON.stringify(headers.map((header) => header.trim().toLowerCase()));

export function ImportTemplates({ source, headers, mapping, onLoad, disabled }) {
  const { api } = useSession();
  const remote = useRemote(endpoint(path, { source }), []);
  const [name, setName] = useState('');
  const [selected, setSelected] = useState('');
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const compatible = remote.data.filter((item) => headerKey(item.headers) === headerKey(headers));
  const chosen = compatible.find((item) => String(item.id) === selected);

  async function save() {
    setPending(true);
    setError('');
    try {
      const fields = Object.fromEntries(Object.entries(mapping).filter(([, value]) => value));
      await api(path, { method: 'POST', body: { source, name, headers, mapping: fields } });
      setName('');
      remote.refresh();
    } catch (failure) { setError(failure.message); }
    finally { setPending(false); }
  }

  return <Stack spacing={1}>
    {(error || remote.error) && <Alert severity="error">{error || remote.error}</Alert>}
    {compatible.length > 0 && <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
      <SelectField label="Saved mappings" value={chosen ? selected : ''} optional placeholder="Choose a mapping"
        disabled={disabled} options={compatible.map((item) => ({ value: String(item.id), label: item.name }))} onChange={setSelected} />
      <Button type="button" variant="outlined" disabled={disabled || !chosen} onClick={() => onLoad(chosen.mapping)}>Use mapping</Button>
    </Stack>}
    <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
      <Field label="Mapping name" value={name} onChange={setName} disabled={disabled || pending} />
      <Button type="button" variant="outlined" onClick={save} disabled={disabled || pending || !name.trim() || !Object.values(mapping).some(Boolean)}
        sx={{ whiteSpace: 'nowrap' }}>Save mapping</Button>
    </Stack>
  </Stack>;
}
