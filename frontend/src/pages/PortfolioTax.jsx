import { useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Box, Button, Checkbox, Divider, FormControlLabel, Stack, TableCell, TableRow, Typography } from '@mui/material';
import { endpoint, useRemote, useSession } from '../api';
import { dateLabel, inr, label, number, today } from '../format';
import { DataTable, Field, PageHeader, Panel, RemoteState, SelectField } from '../ui';

const regimes = [
  { value: 'NEW', label: 'New regime' },
  { value: 'OLD_UNDER_60', label: 'Old regime · Under 60' },
  { value: 'OLD_60_TO_79', label: 'Old regime · Age 60–79' },
  { value: 'OLD_80_OR_OVER', label: 'Old regime · Age 80 or over' },
];
const brokers = { ZERODHA: 'Zerodha', GROWW: 'Groww', MANUAL: 'Manual' };
const moneyInput = { htmlInput: { min: 0, step: '0.0001' } };
const pageSize = 25;

function AmountRow({ title, amount, strong }) {
  return <Stack direction="row" spacing={2} sx={{ justifyContent: 'space-between', alignItems: 'baseline' }}>
    <Typography variant="body2">{title}</Typography>
    <Typography variant="body2" sx={{ fontWeight: strong ? 750 : 500, textAlign: 'right' }}>{inr(amount)}</Typography>
  </Stack>;
}

function TaxEstimate({ report }) {
  const { api } = useSession();
  const [form, setForm] = useState({ regime: 'NEW', otherTaxableIncome: '', additionalDividends: '', taxWithheld: '', confirmed: false });
  const [estimate, setEstimate] = useState(null);
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  function update(key, value) {
    setForm((previous) => ({ ...previous, [key]: value }));
    setEstimate(null);
    setError('');
  }

  async function calculate(event) {
    event.preventDefault();
    setError('');
    setEstimate(null);
    setPending(true);
    try {
      setEstimate(await api('/portfolio/tax/estimate', { method: 'POST', body: {
        ...form, year: report.year, additionalDividends: form.additionalDividends || null, taxWithheld: form.taxWithheld || null,
      } }));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setPending(false);
    }
  }

  return <Panel title="Tax estimate">
    <Stack component="form" onSubmit={calculate} spacing={1.5} sx={{ px: 2.5, pb: 2.5 }}>
      <Typography variant="body2" color="text.secondary">
        For an Indian resident individual. Includes 4% cess and uses current-year losses recorded in the report.
        The estimate is before capital gains basic-exemption adjustments, rebates, surcharge and carried-forward losses.
      </Typography>
      {report.estimateUnavailable ? <Alert severity="info">{report.estimateUnavailable}</Alert> : <>
        <Box className="form-grid">
          <SelectField label="Tax regime" options={regimes} value={form.regime} disabled={pending}
            onChange={(value) => update('regime', value)} />
          <Field label="Other taxable income (INR)" type="number" required value={form.otherTaxableIncome} disabled={pending}
            helperText="After deductions. Exclude dividends and capital gains." slotProps={moneyInput}
            onChange={(value) => update('otherTaxableIncome', value)} />
          <Field label="Unrecorded gross dividends (INR)" type="number" value={form.additionalDividends} disabled={pending}
            helperText="Add dividends missing from Portfolio, before TDS." slotProps={moneyInput}
            onChange={(value) => update('additionalDividends', value)} />
          <Field label="Portfolio TDS withheld (INR)" type="number" value={form.taxWithheld} disabled={pending}
            helperText="Use the portfolio TDS in Form 26AS for this year." slotProps={moneyInput}
            onChange={(value) => update('taxWithheld', value)} />
        </Box>
        <Typography variant="body2" color="text.secondary">
          Compare the sale lots with your broker’s capital gains report. The app treats each broker as one holding account per
          instrument and calculates eligible listed equity and equity-oriented fund gains. The fees used for tax must exclude STT.
        </Typography>
        <FormControlLabel label="I checked the purchase history, STT eligibility and deductible fees for these sales."
          control={<Checkbox checked={form.confirmed} disabled={pending} onChange={(event) => update('confirmed', event.target.checked)} />} />
        {error && <Alert severity="error">{error}</Alert>}
        <Box><Button variant="contained" type="submit" disabled={pending || !form.confirmed}>
          {pending ? 'Calculating…' : 'Calculate estimate'}</Button></Box>
      </>}
      {estimate && <Stack spacing={0.8} aria-live="polite">
        <Divider sx={{ my: 0.5 }} />
        <AmountRow title="Short-term gains tax" amount={estimate.shortTermTax} />
        <AmountRow title="Long-term gains tax" amount={estimate.longTermTax} />
        <AmountRow title="Long-term gains exemption used" amount={estimate.longTermExemption} />
        <AmountRow title="Gross dividends" amount={estimate.grossDividends} />
        <AmountRow title="Dividend tax at slab rates" amount={estimate.dividendTax} />
        <AmountRow title="Health and education cess" amount={estimate.cess} />
        <AmountRow title="Estimated portfolio tax before TDS" amount={estimate.taxBeforeWithholding} strong />
        <AmountRow title="Tax withheld" amount={estimate.taxWithheld} />
        <AmountRow title={Number(estimate.taxAfterWithholding) < 0 ? 'Withholding above this estimate' : 'Estimate after TDS'}
          amount={Math.abs(Number(estimate.taxAfterWithholding))} strong />
      </Stack>}
    </Stack>
  </Panel>;
}

function TaxYear({ year }) {
  const remote = useRemote(endpoint('/portfolio/tax', { year }));
  const [page, setPage] = useState(0);
  const [reviewPage, setReviewPage] = useState(0);
  const data = remote.data;
  return <RemoteState {...remote} hasData={Boolean(data)}>
    {data && <Stack spacing={2}>
      <Box className="dashboard-lower">
        <Panel title={`FY ${year}–${String(year + 1).slice(-2)} activity`}>
          <Stack spacing={1} sx={{ px: 2.5, pb: 2.5 }}>
            <AmountRow title="Short-term equity gain or loss" amount={data.shortTermGain} />
            <AmountRow title="Long-term equity gain or loss" amount={data.longTermGain} />
            <AmountRow title="Recorded gross dividends" amount={data.grossDividends} />
            <Typography variant="body2" color="text.secondary">
              {data.saleCount} recorded {data.saleCount === 1 ? 'sale' : 'sales'} · {data.dividendCount} recorded {data.dividendCount === 1 ? 'dividend' : 'dividends'}
            </Typography>
          </Stack>
        </Panel>
        <TaxEstimate report={data} />
      </Box>
      {data.reviews.length > 0 && <Panel title="Sales to review">
        <DataTable columns={['Instrument', 'Broker', 'Sold', 'Review']}
          rows={data.reviews.slice(reviewPage * pageSize, (reviewPage + 1) * pageSize)}
          page={{ page: reviewPage, total: data.reviews.length }} onPage={setReviewPage}
          render={(row) => <TableRow key={row.saleId}>
            <TableCell>{row.instrument}</TableCell><TableCell>{brokers[row.broker] ?? row.broker}</TableCell>
            <TableCell>{dateLabel(row.date)}</TableCell><TableCell>{row.reason}</TableCell>
          </TableRow>} />
      </Panel>}
      <Panel title="Realized sale lots" action={<Button component={Link} to="/imports">Import trades</Button>}>
        <DataTable columns={['Instrument', 'Broker', 'Bought', 'Sold', 'Units', 'Net proceeds', 'Cost', 'Gain or loss', 'Term']}
          rows={data.lots.slice(page * pageSize, (page + 1) * pageSize)} page={{ page, total: data.lots.length }} onPage={setPage}
          empty="No matched sales for this financial year"
          render={(row) => <TableRow key={`${row.saleId}-${row.purchaseId}`}>
            <TableCell>{row.instrument}</TableCell><TableCell>{brokers[row.broker] ?? row.broker}</TableCell>
            <TableCell>{dateLabel(row.bought)}</TableCell><TableCell>{dateLabel(row.sold)}</TableCell>
            <TableCell>{number(row.units)}</TableCell><TableCell>{inr(row.proceeds)}</TableCell>
            <TableCell>{inr(row.cost)}</TableCell><TableCell>{inr(row.gain)}</TableCell><TableCell>{label(row.term)}</TableCell>
          </TableRow>} />
      </Panel>
    </Stack>}
  </RemoteState>;
}

export function PortfolioTax() {
  const [calendarYear, month] = today().split('-').map(Number);
  const currentYear = month < 4 ? calendarYear - 1 : calendarYear;
  const [year, setYear] = useState(currentYear);
  const [yearInput, setYearInput] = useState(String(currentYear));
  return <>
    <PageHeader title="Portfolio tax" description="Review realized gains, dividends and a portfolio tax estimate for an Indian financial year.">
      <Button component={Link} to="/portfolio" variant="outlined">Back to portfolio</Button>
    </PageHeader>
    <Box component="form" className="actions" sx={{ mb: 2 }} onSubmit={(event) => {
      event.preventDefault();
      setYear(Number(yearInput));
    }}>
      <Field label="Financial year starting April" type="number" value={yearInput} onChange={setYearInput} required
        slotProps={{ htmlInput: { min: 1900, max: currentYear, step: 1 } }} />
      <Button type="submit" variant="outlined">View year</Button>
    </Box>
    <TaxYear key={year} year={year} />
  </>;
}
