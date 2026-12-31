import { useState } from 'react';
import { Button, TableCell, TableRow } from '@mui/material';
import { endpoint, useRemote, useSession } from '../api';
import { dateLabel, label } from '../format';
import { DataTable, DeleteDialog, Panel, RemoteState, StatusChip } from '../ui';

export function ImportHistory() {
  const [page, setPage] = useState(0);
  const [undo, setUndo] = useState(null);
  const { api } = useSession();
  const remote = useRemote(endpoint('/imports/history', { page }));

  return <>
    <Panel title="Import history">
      <RemoteState {...remote} hasData={Boolean(remote.data)}>
        <DataTable columns={['Date', 'Source', 'Rows', 'Status', 'Actions']} rows={remote.data?.items ?? []}
          page={remote.data} onPage={setPage} empty="No completed imports" render={(item) => <TableRow key={item.id}>
            <TableCell>{dateLabel(item.createdAt.slice(0, 10))}</TableCell>
            <TableCell>{label(item.source)}</TableCell>
            <TableCell>{item.importedRows}</TableCell>
            <TableCell><StatusChip value={item.status} /></TableCell>
            <TableCell>{item.status === 'COMMITTED' && ['GENERIC', 'BANK_STATEMENT'].includes(item.source) &&
              <Button size="small" onClick={() => setUndo(item)}>Undo import</Button>}</TableCell>
          </TableRow>} />
      </RemoteState>
    </Panel>
    {undo && <DeleteDialog title="Undo this import?" description="The entries created by this batch will be removed from your ledger."
      onClose={() => setUndo(null)} onDelete={async () => {
        await api('/imports/' + undo.id + '/undo', { method: 'POST' });
        remote.refresh();
      }} />}
  </>;
}
