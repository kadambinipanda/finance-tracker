import { useId, useRef, useState } from 'react';
import { Box, Button, IconButton, Popover, Stack, TextField } from '@mui/material';
import { CalendarMonthOutlined, ChevronLeft, ChevronRight } from '@mui/icons-material';
import { monthLabel, shortMonth, thisMonth } from './format';

const months = Array.from({ length: 12 }, (_, index) => String(index + 1).padStart(2, '0'));

export function ReportingMonthPicker({ value, onChange }) {
  const id = useId();
  const anchor = useRef(null);
  const [open, setOpen] = useState(false);
  const [year, setYear] = useState(value.slice(0, 4));
  const validYear = year.length === 4 && Number(year) > 0;
  const navigationYear = validYear ? Number(year) : Number(value.slice(0, 4));

  function openPicker() {
    setYear(value.slice(0, 4));
    setOpen(true);
  }

  function choose(month) {
    onChange(month);
    setOpen(false);
  }

  return <>
    <Button ref={anchor} variant="outlined" color="inherit" onClick={openPicker}
      aria-label={'Reporting month, ' + monthLabel(value)} aria-haspopup="dialog" aria-expanded={open}
      aria-controls={open ? id : undefined}
      sx={{ position: 'relative', width: '100%', minHeight: 38, px: 1.5, justifyContent: 'space-between', fontWeight: 500, borderColor: 'divider' }}>
      <Box component="span" sx={{ position: 'absolute', top: -8, left: 9, px: 0.5, fontSize: 11,
        bgcolor: 'background.default', color: 'text.secondary' }}>Reporting month</Box>
      {monthLabel(value)}
      <CalendarMonthOutlined fontSize="small" />
    </Button>
    <Popover id={id} open={open} anchorEl={anchor.current} onClose={() => setOpen(false)}
      anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }} transformOrigin={{ vertical: 'top', horizontal: 'right' }}
      slotProps={{ paper: { role: 'dialog', 'aria-label': 'Choose reporting month', sx: { width: 282, mt: 0.75, p: 1.5 } } }}>
      <Stack direction="row" spacing={1.5} sx={{ alignItems: 'center', justifyContent: 'space-between', mb: 1.5 }}>
        <IconButton aria-label="Previous year" disabled={navigationYear <= 1}
          onClick={() => setYear(String(navigationYear - 1).padStart(4, '0'))}><ChevronLeft /></IconButton>
        <TextField size="small" label="Year" value={year} onChange={(event) => {
          if (/^\d{0,4}$/.test(event.target.value)) setYear(event.target.value);
        }} sx={{ width: 92 }} slotProps={{ htmlInput: { inputMode: 'numeric', maxLength: 4, style: { textAlign: 'center' } } }} />
        <IconButton aria-label="Next year" disabled={navigationYear >= 9999}
          onClick={() => setYear(String(navigationYear + 1).padStart(4, '0'))}><ChevronRight /></IconButton>
      </Stack>
      <Box sx={{ display: 'grid', gridTemplateColumns: 'repeat(3, minmax(0, 1fr))', gap: 0.5 }}>
        {months.map((month) => {
          const selectedMonth = year + '-' + month;
          const selected = selectedMonth === value;
          return <Button key={month} size="small" disabled={!validYear} aria-pressed={selected} autoFocus={selected}
            variant={selected ? 'contained' : 'text'} onClick={() => choose(selectedMonth)}>
            {shortMonth('2000-' + month)}
          </Button>;
        })}
      </Box>
      <Box sx={{ mt: 1, display: 'flex', justifyContent: 'flex-end' }}>
        <Button size="small" onClick={() => choose(thisMonth())}>This month</Button>
      </Box>
    </Popover>
  </>;
}
