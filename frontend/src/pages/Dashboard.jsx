import { Link } from 'react-router-dom';
import { useState } from 'react';
import { Alert, Box, Button, LinearProgress, Stack, Typography } from '@mui/material';
import {
  AccountBalanceWalletOutlined, ArrowDownwardOutlined, ArrowUpwardOutlined, ChevronRightOutlined, SavingsOutlined, ShowChartOutlined,
} from '@mui/icons-material';
import {
  Bar, CartesianGrid, Cell, ComposedChart, Line, Pie, PieChart, ResponsiveContainer, Tooltip, XAxis, YAxis,
} from 'recharts';
import { endpoint, useRemote } from '../api';
import { inr, number, shortMonth, thisMonth } from '../format';
import { ReportingMonthPicker } from '../ReportingMonthPicker';
import { Empty, PageHeader, Panel, RemoteState, StatusChip } from '../ui';

const greens = ['#1b7157', '#62a887', '#afcda9', '#6279c8', '#d6b07b', '#9c83bd'];
const incomeColor = '#2e8b6d';
const expenseColor = '#9ab5ee';
const savingsColor = '#875426';
const contributionColor = '#8876ba';
const cashFlowLabels = { income: 'Income', expenses: 'Expenses', savings: 'Net savings', contributions: 'Savings contributions' };

function Metric({ title, amount, icon: Icon, tone = '', note }) {
  return <Panel className="metric">
    <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }} spacing={1}>
      <Typography variant="body2" className="metric-label">{title}</Typography>
      <Box className={'metric-icon ' + tone}><Icon sx={{ fontSize: 18 }} /></Box>
    </Stack>
    <Typography className="metric-value">{inr(amount)}</Typography>
    {note && <Typography variant="caption" color="text.secondary">{note}</Typography>}
  </Panel>;
}

function CashFlow({ trend }) {
  const legend = <Box className="chart-legend">
    <span className="legend-item"><i className="swatch" style={{ background: incomeColor }} />Income</span>
    <span className="legend-item"><i className="swatch" style={{ background: expenseColor }} />Expenses</span>
    <span className="legend-item"><i className="swatch" style={{ background: contributionColor }} />Savings contributions</span>
    <span className="legend-item"><i className="swatch" style={{ background: savingsColor }} />Net savings</span>
  </Box>;
  const minimum = Math.min(0, ...trend.map((entry) => Number(entry.netSavings)));
  const maximum = Math.max(0, ...trend.flatMap((entry) => [Number(entry.income), Number(entry.expense), Number(entry.netSavings), Number(entry.savingsContributions ?? 0)]));
  const formatAxis = (amount) => Math.abs(amount) >= 1000 ? '₹' + number(amount / 1000) + 'k' : '₹' + amount;
  return <Panel title="Income, spending and savings" action={legend}>
    <Box className="chart-area" aria-label="Income, spending, savings contributions and net savings over six months">
      <ResponsiveContainer width="100%" height="100%">
        <ComposedChart data={trend.map((entry) => ({
          month: shortMonth(entry.month), income: Number(entry.income), expenses: Number(entry.expense), savings: Number(entry.netSavings),
          contributions: Number(entry.savingsContributions ?? 0),
        }))} barSize={17} margin={{ top: 8, right: 8, bottom: 4, left: 0 }}>
          <CartesianGrid stroke="#e6ebe6" vertical={false} strokeDasharray="3 3" />
          <XAxis dataKey="month" axisLine={false} tickLine={false} tickMargin={9} tick={{ fill: '#5e6b67', fontSize: 12 }} />
          <YAxis width={60} axisLine={false} tickLine={false} tickMargin={7} tickCount={5} domain={[minimum, maximum || 1000]}
            tick={{ fill: '#5e6b67', fontSize: 11 }} tickFormatter={formatAxis} />
          <Tooltip cursor={{ fill: '#eff5ef' }} formatter={(value, name) => [inr(value), cashFlowLabels[name]]} />
          <Bar dataKey="income" fill={incomeColor} radius={[4, 4, 0, 0]} isAnimationActive={false} />
          <Bar dataKey="expenses" fill={expenseColor} radius={[4, 4, 0, 0]} isAnimationActive={false} />
          <Bar dataKey="contributions" fill={contributionColor} radius={[4, 4, 0, 0]} isAnimationActive={false} />
          <Line type="linear" dataKey="savings" stroke={savingsColor} strokeWidth={2} dot={{ r: 3 }} isAnimationActive={false} />
        </ComposedChart>
      </ResponsiveContainer>
    </Box>
  </Panel>;
}

function CategoryBreakdown({ title, categories, total, empty, limit = categories.length }) {
  const visible = categories.slice(0, limit).map((row) => ({ id: row.categoryId, name: row.category, value: Number(row.amount) }));
  const other = categories.slice(limit).reduce((sum, row) => sum + Number(row.amount), 0);
  if (other > 0) visible.push({ id: 'other', name: 'Other categories', value: other });
  const chartData = visible.length ? visible : [{ id: 'empty', value: 1 }];
  return <Panel title={title}>
    <Box className="spend-layout">
      <Box className="donut">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie data={chartData} dataKey="value" innerRadius={54} outerRadius={68}
              stroke="none" paddingAngle={visible.length > 1 ? 3 : 0} isAnimationActive={false}>
              {chartData.map((row, index) => <Cell key={row.id} fill={visible.length ? greens[index % greens.length] : '#e7eee8'} />)}
            </Pie>
            {visible.length > 0 && <Tooltip formatter={(value) => inr(value)} />}
          </PieChart>
        </ResponsiveContainer>
        <Box className="donut-total"><strong>{inr(total)}</strong></Box>
      </Box>
      {visible.length ? visible.map((row, index) => <Box className="breakdown-row" key={row.id}>
        <i className="swatch" style={{ background: greens[index % greens.length] }} /><span>{row.name}</span><b>{inr(row.value)}</b>
      </Box>) : <Typography variant="body2" color="text.secondary" align="center">{empty}</Typography>}
    </Box>
  </Panel>;
}

function BudgetOverview({ rows }) {
  return <Panel title="Budget status" action={<Button component={Link} to="/budgets" endIcon={<ChevronRightOutlined />}>Budgets</Button>}>
    {!rows.length && <Empty title="No budgets for this month" detail="Set a category limit to track your spending." />}
    {rows.slice(0, 4).map((budget) => <Box className="list-line" key={budget.id}>
      <Stack direction="row" sx={{ alignItems: 'center', justifyContent: 'space-between' }} spacing={1}>
        <Typography variant="subtitle2">{budget.category}</Typography>
        <StatusChip value={budget.status} />
      </Stack>
      <LinearProgress variant="determinate" sx={{ my: 1.1, height: 6, borderRadius: 6 }}
        value={Math.min(100, Number(budget.spent) * 100 / Number(budget.limitAmount))}
        color={budget.status === 'OVER' ? 'error' : budget.status === 'NEAR_LIMIT' ? 'warning' : 'primary'} />
      <Typography variant="caption" color="text.secondary">{inr(budget.spent)} of {inr(budget.limitAmount)}</Typography>
    </Box>)}
  </Panel>;
}

function GoalOverview({ rows }) {
  return <Panel title="Goal progress" action={<Button component={Link} to="/goals" endIcon={<ChevronRightOutlined />}>Goals</Button>}>
    {!rows.length && <Empty title="No active goals" detail="Create a goal to calculate your monthly contribution." />}
    {rows.slice(0, 4).map(({ goal, plan }) => <Box className="list-line" key={goal.id}>
      <Stack direction="row" spacing={1} sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
        <Typography variant="subtitle2">{goal.name}</Typography><StatusChip value={plan.calculation.progress} />
      </Stack>
      <Typography variant="body2" color="text.secondary" sx={{ mt: 0.4 }}>
        {plan.calculation.months > 0 ? inr(plan.calculation.requiredMonthly) + ' per month'
          : inr(plan.calculation.neededNow) + ' needed now'}
      </Typography>
    </Box>)}
  </Panel>;
}

export function Dashboard() {
  const [month, setMonth] = useState(thisMonth);
  const { data, error, loading } = useRemote(endpoint('/dashboard/summary', { month }));
  const previous = data?.trend.at(-2)?.expense;
  const spendingChange = Number(data?.expenses) - Number(previous);
  const comparison = previous != null && Number(previous) > 0
    ? spendingChange === 0 ? 'Same as the previous month' : inr(Math.abs(spendingChange)) + (spendingChange > 0 ? ' more' : ' less') + ' than last month'
    : undefined;
  return <>
    <PageHeader title="Dashboard" description="Track your cash flow, budgets and investments.">
      <Box sx={{ width: { xs: '100%', sm: 175 } }}><ReportingMonthPicker value={month} onChange={setMonth} /></Box>
    </PageHeader>
    <RemoteState error={error} loading={loading} hasData={Boolean(data)}>
      {data && <>
        <Box className="card-grid dashboard-metrics">
          <Metric title="Net worth" amount={data.netWorth} icon={AccountBalanceWalletOutlined} note={data.portfolio.missingPrices ? 'Some prices are missing' : undefined} />
          <Metric title="Monthly income" amount={data.income} icon={ArrowDownwardOutlined} tone="blue" />
          <Metric title="Monthly expenses" amount={data.expenses} icon={ArrowUpwardOutlined} tone="amber" note={comparison} />
          <Metric title="Savings contributions" amount={data.savingsContributions} icon={SavingsOutlined} tone="blue" />
          <Metric title="Portfolio value" amount={data.portfolio.currentValue} icon={ShowChartOutlined} tone="violet" />
        </Box>
        {data.portfolio.missingPrices > 0 && <Alert severity="info" sx={{ mb: 2 }}>
          Add prices for {data.portfolio.missingPrices} holdings to complete net worth.
        </Alert>}
        <Box className="chart-grid">
          <CashFlow trend={data.trend} />
          <CategoryBreakdown title="Spending by category" categories={data.spendByCategory} total={data.expenses}
            empty="No expenses this month." limit={5} />
        </Box>
        <Box className="category-grid">
          <CategoryBreakdown title="Income by category" categories={data.incomeByCategory} total={data.income}
            empty="No income this month." />
          <CategoryBreakdown title="Savings by category" categories={data.savingsByCategory} total={data.savingsContributions}
            empty="No savings contributions this month." />
        </Box>
        <Box className="dashboard-lower"><BudgetOverview rows={data.budgets} /><GoalOverview rows={data.goals} /></Box>
        {!!data.recurringExpenses?.length && <Box sx={{ mt: 2 }}><Panel title="Possible recurring bills">
          {data.recurringExpenses.map((row) => <Box className="list-line" key={row.label + row.lastDate + row.typicalAmount}>
            <Stack direction="row" spacing={1} sx={{ justifyContent: 'space-between' }}>
              <Typography variant="subtitle2">{row.label}</Typography><Typography variant="subtitle2">{inr(row.typicalAmount)}</Typography>
            </Stack>
            <Typography variant="caption" color="text.secondary">Similar payments in {row.occurrences} months</Typography>
          </Box>)}
        </Panel></Box>}
      </>}
    </RemoteState>
  </>;
}
