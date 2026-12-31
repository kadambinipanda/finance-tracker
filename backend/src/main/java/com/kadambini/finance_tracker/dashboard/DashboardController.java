package com.kadambini.finance_tracker.dashboard;

import com.kadambini.finance_tracker.accounts.AccountService;
import com.kadambini.finance_tracker.budgets.BudgetService;
import com.kadambini.finance_tracker.categories.CategoryService;
import com.kadambini.finance_tracker.categories.CategoryService.Kind;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.goals.GoalService;
import com.kadambini.finance_tracker.portfolio.PortfolioService;
import com.kadambini.finance_tracker.transactions.LedgerService;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@RestController
@RequestMapping("/api/v1/dashboard")
class DashboardController {
    record CategoryTotal(long categoryId, String category, BigDecimal amount) {}

    record Summary(YearMonth month, BigDecimal accountBalance, BigDecimal netWorth,
                   BigDecimal income, BigDecimal expenses, BigDecimal savingsContributions,
                   List<CategoryTotal> spendByCategory, List<CategoryTotal> incomeByCategory, List<CategoryTotal> savingsByCategory,
                   List<LedgerService.Trend> trend,
                   List<BudgetService.Status> budgets, List<GoalService.Item> goals, PortfolioService.Summary portfolio,
                   List<LedgerService.RecurringExpense> recurringExpenses) {}

    private final AccountService accounts;
    private final LedgerService ledger;
    private final CategoryService categories;
    private final BudgetService budgets;
    private final GoalService goals;
    private final PortfolioService portfolio;

    DashboardController(AccountService accounts, LedgerService ledger, CategoryService categories, BudgetService budgets,
                        GoalService goals, PortfolioService portfolio) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.categories = categories;
        this.budgets = budgets;
        this.goals = goals;
        this.portfolio = portfolio;
    }

    @GetMapping("/summary")
    @Transactional(readOnly = true)
    Summary summary(Principal principal, @RequestParam(required = false) YearMonth month) {
        long user = Api.user(principal);
        var selected = month == null ? YearMonth.now(ZoneOffset.UTC) : month;
        var start = selected.minusMonths(5).atDay(1);
        var end = selected.plusMonths(1).atDay(1);
        var amounts = ledger.categoryAmounts(user, selected.atDay(1), end, List.of(Kind.INCOME, Kind.EXPENSE, Kind.SAVINGS));
        var names = categories.byIds(user, amounts.stream().map(LedgerService.CategoryAmount::categoryId).distinct().toList());
        var byCategory = amounts.stream().collect(Collectors.groupingBy(LedgerService.CategoryAmount::type, Collectors.mapping(
                row -> new CategoryTotal(row.categoryId(), names.get(row.categoryId()).name(), row.amount()), Collectors.toList())));
        var spend = amounts.stream().filter(row -> row.type() == Kind.EXPENSE).toList();
        var existing = ledger.trend(user, start, end).stream().collect(
                Collectors.toMap(LedgerService.Trend::month, Function.identity()));
        var trend = IntStream.range(0, 6).mapToObj(start::plusMonths).map(date ->
                existing.getOrDefault(date, new LedgerService.Trend(date, Money.ZERO, Money.ZERO, Money.ZERO))).toList();
        var total = accounts.openingTotal(user).add(ledger.totalDelta(user));
        var investments = portfolio.summary(user, false);
        var thisMonth = trend.getLast();
        return new Summary(selected, total, total.add(investments.currentValue()), thisMonth.income(), thisMonth.expense(), thisMonth.savingsContributions(),
                byCategory.getOrDefault(Kind.EXPENSE, List.of()), byCategory.getOrDefault(Kind.INCOME, List.of()),
                byCategory.getOrDefault(Kind.SAVINGS, List.of()), trend, budgets.status(user, selected, spend), goals.upcoming(user), investments,
                ledger.recurringExpenses(user, end));
    }
}
