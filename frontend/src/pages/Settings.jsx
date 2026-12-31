import { useState } from 'react';
import { Alert, Box, Button, Stack, Typography } from '@mui/material';
import { useRemote, useSession } from '../api';
import { Field, FormDialog, PageHeader, Panel } from '../ui';

export function Settings() {
  const { api, signOut } = useSession();
  const sharing = useRemote('/auth/sharing');
  const [email, setEmail] = useState('');
  const [invite, setInvite] = useState(null);
  const [password, setPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [deleting, setDeleting] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');

  async function run(fn) {
    setPending(true);
    setError('');
    try { await fn(); }
    catch (failure) { setError(failure.message); }
    finally { setPending(false); }
  }

  async function exportData() {
    const data = await api('/workspace/export');
    const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }));
    const download = document.createElement('a');
    download.href = url;
    download.download = 'finance-tracker-export.json';
    download.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  return <>
    <PageHeader title="Settings" description="Manage your data and workspace access." />
    {(error || sharing.error) && <Alert severity="error" sx={{ mb: 2 }}>{error || sharing.error}</Alert>}
    <Stack spacing={2}>
      {sharing.data?.canInvite && <Panel title="Invitations">
        <Stack component="form" spacing={1.5} sx={{ p: 2.5, pt: 0 }} onSubmit={(event) => {
          event.preventDefault();
          run(async () => setInvite(await api('/auth/invites', { method: 'POST', body: { email } })));
        }}>
          <Field label="Invitee email" value={email} onChange={setEmail} type="email" required disabled={pending} />
          <Box><Button type="submit" variant="contained" disabled={pending}>Create one-time invite</Button></Box>
          {invite && <Alert severity="success" action={<Button color="inherit" size="small"
            onClick={() => run(() => navigator.clipboard.writeText(invite.code))}>Copy code</Button>}>
            Share this code with {invite.email}. It expires in 7 days.<Typography component="div" sx={{ overflowWrap: 'anywhere' }}>{invite.code}</Typography>
          </Alert>}
        </Stack>
      </Panel>}
      <Panel title="Your data">
        <Box className="actions" sx={{ p: 2.5, pt: 0 }}>
          <Button variant="outlined" disabled={pending} onClick={() => run(exportData)}>Export workspace</Button>
          <Button color="error" onClick={() => { setPassword(''); setConfirmation(''); setDeleting(true); }}>Delete workspace</Button>
        </Box>
      </Panel>
    </Stack>
    {deleting && <FormDialog title="Delete workspace?" submit="Permanently delete" onClose={() => setDeleting(false)} onSave={async () => {
      await api('/workspace/delete', { method: 'POST', body: { password, confirmation } });
      signOut();
    }}>
      <Typography>This permanently deletes your account and its financial records.</Typography>
      <Field label="Password" type="password" value={password} onChange={setPassword} autoComplete="current-password" required />
      <Field label="Type DELETE to confirm" value={confirmation} onChange={setConfirmation} autoComplete="off" required />
    </FormDialog>}
  </>;
}
