package com.kadambini.finance_tracker.goals;

import com.kadambini.finance_tracker.accounts.AccountService;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.common.UserWriteLock;
import com.kadambini.finance_tracker.portfolio.PortfolioService;
import com.kadambini.finance_tracker.transactions.LedgerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class GoalService {
    public enum Priority { LOW, MEDIUM, HIGH }
    public enum Status { ACTIVE, COMPLETED, PAUSED }

    public record Allocation(Long accountId, Long instrumentId, @NotNull BigDecimal percent) {}

    public record Input(@NotBlank @Size(max = 100) String name, @NotNull BigDecimal targetAmount,
                        @NotNull LocalDate targetDate, @NotNull BigDecimal expectedReturn, @NotNull BigDecimal inflationRate,
                        @NotNull Priority priority, @NotNull Status status, @NotNull BigDecimal currentSavings,
                        @NotNull BigDecimal monthlyContribution, @Size(max = 30) List<@Valid @NotNull Allocation> allocations) {}

    public record Simulation(Long goalId, BigDecimal targetAmount, LocalDate targetDate, BigDecimal expectedReturn,
                             BigDecimal inflationRate, BigDecimal currentSavings, BigDecimal monthlyContribution) {}

    public record Goal(long id, String name, BigDecimal targetAmount, LocalDate targetDate, BigDecimal expectedReturn,
                       BigDecimal inflationRate, Priority priority, Status status, BigDecimal currentSavings,
                       BigDecimal monthlyContribution) {}

    public record Item(Goal goal, List<Allocation> allocations, Plan plan) {}

    public record Plan(BigDecimal currentSavings, BigDecimal linkedSavings, BigDecimal monthlyContribution,
                       int unavailableLinks, GoalMath.Plan calculation) {}

    public record SavingsSuggestion(int monthsWithHistory, LocalDate firstMonth, LocalDate lastMonth,
                                    BigDecimal averageNetSavings, BigDecimal monthlyTarget,
                                    Integer monthsToTarget, BigDecimal affordableTarget) {}

    private record Link(long goalId, Long accountId, Long instrumentId, BigDecimal percent) {
        Allocation view() {
            return new Allocation(accountId, instrumentId, percent);
        }
    }

    private record Values(Map<Long, BigDecimal> accountBalances, Map<Long, BigDecimal> holdings) {}

    private final JdbcClient db;
    private final AccountService accounts;
    private final LedgerService ledger;
    private final PortfolioService portfolio;
    private final UserWriteLock lock;

    GoalService(JdbcClient db, AccountService accounts, LedgerService ledger, PortfolioService portfolio, UserWriteLock lock) {
        this.db = db;
        this.accounts = accounts;
        this.ledger = ledger;
        this.portfolio = portfolio;
        this.lock = lock;
    }

    Api.Page<Item> list(long user, int page, int size) {
        int offset = Api.Page.offset(page, size);
        var goals = db.sql("""
                SELECT * FROM goals WHERE user_id = :user ORDER BY target_date, id LIMIT :size OFFSET :offset
                """).param("user", user).param("size", size).param("offset", offset).query(Goal.class).list();
        long total = db.sql("SELECT COUNT(*) FROM goals WHERE user_id = :user")
                .param("user", user).query(Long.class).single();
        return new Api.Page<>(items(user, goals), page, size, total);
    }

    public List<Item> upcoming(long user) {
        var goals = db.sql("""
                SELECT * FROM goals WHERE user_id = :user AND status = 'ACTIVE' ORDER BY target_date, id LIMIT 5
                """).param("user", user).query(Goal.class).list();
        return items(user, goals);
    }

    SavingsSuggestion suggestSavings(long user, LocalDate date, BigDecimal alreadySaved) {
        var today = today();
        if (date != null && date.isBefore(today)) {
            throw Api.invalid("Choose today or a future date for the savings estimate.");
        }
        var end = today.withDayOfMonth(1);
        var monthsWithHistory = ledger.recentRecordedMonths(user, end, 3);
        var saved = alreadySaved == null ? Money.ZERO : nonnegative(alreadySaved);
        var monthsToTarget = date == null ? null : GoalMath.monthsUntil(today, targetDate(date));
        if (monthsWithHistory.isEmpty()) {
            return new SavingsSuggestion(0, null, null, null, null, monthsToTarget, null);
        }
        var average = monthsWithHistory.stream().map(month -> month.netSavings().subtract(month.savingsContributions()))
                .reduce(Money.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(monthsWithHistory.size()), 4, RoundingMode.HALF_UP);
        var monthly = average.max(Money.ZERO).setScale(0, RoundingMode.DOWN);
        var affordable = monthsToTarget == null ? null : saved.add(monthly.multiply(BigDecimal.valueOf(monthsToTarget)));
        return new SavingsSuggestion(monthsWithHistory.size(), monthsWithHistory.getLast().month(),
                monthsWithHistory.getFirst().month(), average, monthly, monthsToTarget, affordable);
    }

    Item read(long user, long id) {
        return items(user, List.of(require(user, id))).getFirst();
    }

    private Goal require(long user, long id) {
        return db.sql("SELECT * FROM goals WHERE user_id = :user AND id = :id").param("user", user)
                .param("id", id).query(Goal.class).optional().orElseThrow(() -> Api.missing("Goal"));
    }

    @Transactional
    public Item create(long user, Input input) {
        return save(user, input, db.sql("""
                INSERT INTO goals (user_id, name, target_amount, target_date, expected_return, inflation_rate,
                    priority, status, current_savings, monthly_contribution)
                VALUES (:user, :name, :target, :date, :returns, :inflation, :priority, :status, :savings, :monthly)
                RETURNING *
                """));
    }

    @Transactional
    public Item update(long user, long id, Input input) {
        return save(user, input, db.sql("""
                UPDATE goals SET name = :name, target_amount = :target, target_date = :date,
                    expected_return = :returns, inflation_rate = :inflation, priority = :priority,
                    status = :status, current_savings = :savings, monthly_contribution = :monthly
                WHERE user_id = :user AND id = :id RETURNING *
                """).param("id", id));
    }

    @Transactional
    public void delete(long user, long id) {
        lock.acquire(user);
        if (db.sql("DELETE FROM goals WHERE user_id = :user AND id = :id")
                .param("user", user).param("id", id).update() == 0) {
            throw Api.missing("Goal");
        }
    }

    private Item save(long user, Input input, JdbcClient.StatementSpec statement) {
        lock.acquire(user);
        var allocations = input.allocations() == null ? List.<Allocation>of() : input.allocations();
        validateLinks(user, allocations);
        var goal = statement.param("user", user).param("name", input.name().strip())
                .param("target", Money.positive(input.targetAmount())).param("date", targetDate(input.targetDate()))
                .param("returns", rate(input.expectedReturn())).param("inflation", rate(input.inflationRate()))
                .param("priority", input.priority().name()).param("status", input.status().name())
                .param("savings", nonnegative(input.currentSavings())).param("monthly", nonnegative(input.monthlyContribution()))
                .query(Goal.class).optional().orElseThrow(() -> Api.missing("Goal"));
        db.sql("DELETE FROM goal_allocations WHERE user_id = :user AND goal_id = :goal")
                .param("user", user).param("goal", goal.id()).update();
        for (var allocation : allocations) {
            db.sql("""
                    INSERT INTO goal_allocations (user_id, goal_id, account_id, instrument_id, percent)
                    VALUES (:user, :goal, :account, :instrument, :percent)
                    """).param("user", user).param("goal", goal.id()).param("account", allocation.accountId())
                    .param("instrument", allocation.instrumentId()).param("percent", allocation.percent()).update();
        }
        return items(user, List.of(goal)).getFirst();
    }

    private void validateLinks(long user, List<Allocation> allocations) {
        for (var allocation : allocations) {
            if ((allocation.accountId() == null) == (allocation.instrumentId() == null)
                    || allocation.percent().signum() <= 0 || allocation.percent().compareTo(BigDecimal.valueOf(100)) > 0
                    || allocation.percent().scale() > 4) {
                throw Api.invalid("Each allocation needs one account or holding and a percentage greater than 0 and up to 100.");
            }
        }
        var accountIds = allocations.stream().map(Allocation::accountId).filter(Objects::nonNull).toList();
        var instrumentIds = allocations.stream().map(Allocation::instrumentId).filter(Objects::nonNull).toList();
        if (new HashSet<>(accountIds).size() != accountIds.size() || new HashSet<>(instrumentIds).size() != instrumentIds.size()) {
            throw Api.invalid("Each account or holding can be linked once per goal.");
        }
        if (accounts.byIds(user, accountIds).size() != accountIds.size()) {
            throw Api.missing("Account");
        }
        if (!portfolio.ownedInstruments(user, instrumentIds).containsAll(instrumentIds)) {
            throw Api.missing("Holding");
        }
    }

    Plan simulate(long user, Simulation input) {
        var item = input.goalId() == null ? null : read(user, input.goalId());
        var goal = item == null ? null : item.goal();
        var target = input.targetAmount() != null ? input.targetAmount() : goal == null ? null : goal.targetAmount();
        var date = input.targetDate() != null ? input.targetDate() : goal == null ? null : goal.targetDate();
        if (target == null || date == null) {
            throw Api.invalid("Enter a target amount and date for a standalone simulation.");
        }
        var growth = fallback(input.expectedReturn(), goal == null ? Money.ZERO : goal.expectedReturn());
        var inflation = fallback(input.inflationRate(), goal == null ? Money.ZERO : goal.inflationRate());
        var saved = fallback(input.currentSavings(), goal == null ? Money.ZERO : goal.currentSavings());
        var monthly = fallback(input.monthlyContribution(), goal == null ? Money.ZERO : goal.monthlyContribution());
        var linked = item == null ? Money.ZERO : item.plan().linkedSavings();
        int unavailable = item == null ? 0 : item.plan().unavailableLinks();
        return new Plan(saved, linked, monthly, unavailable,
                GoalMath.plan(today(), targetDate(date), Money.positive(target), rate(growth), rate(inflation),
                        nonnegative(saved).add(linked), nonnegative(monthly)));
    }

    private BigDecimal fallback(BigDecimal value, BigDecimal defaultValue) {
        return value == null ? defaultValue : value;
    }

    private List<Item> items(long user, List<Goal> goals) {
        if (goals.isEmpty()) {
            return List.of();
        }
        var links = db.sql("""
                SELECT goal_id, account_id, instrument_id, percent FROM goal_allocations
                WHERE user_id = :user AND goal_id IN (:goals) ORDER BY id
                """).param("user", user).param("goals", goals.stream().map(Goal::id).toList()).query(Link.class).list();
        var grouped = links.stream().collect(Collectors.groupingBy(Link::goalId));
        var accountIds = links.stream().map(Link::accountId).filter(Objects::nonNull).distinct().toList();
        var instrumentIds = links.stream().map(Link::instrumentId).filter(Objects::nonNull).distinct().toList();
        var deltas = ledger.deltas(user, accountIds);
        var balances = new HashMap<Long, BigDecimal>();
        accounts.byIds(user, accountIds).forEach((id, account) ->
                balances.put(id, account.openingBalance().add(deltas.getOrDefault(id, Money.ZERO))));
        var values = new Values(balances, portfolio.holdingValues(user, instrumentIds));
        return goals.stream().map(goal -> item(goal, grouped.getOrDefault(goal.id(), List.of()), values)).toList();
    }

    private Item item(Goal goal, List<Link> links, Values values) {
        var linked = Money.ZERO;
        int unavailable = 0;
        for (Link link : links) {
            var balance = link.accountId() != null ? values.accountBalances().get(link.accountId())
                    : values.holdings().get(link.instrumentId());
            if (balance == null) {
                unavailable++;
            } else {
                linked = linked.add(balance.max(Money.ZERO).multiply(link.percent().movePointLeft(2)));
            }
        }
        linked = Money.round(linked);
        var plan = GoalMath.plan(today(), goal.targetDate(), goal.targetAmount(), goal.expectedReturn(),
                goal.inflationRate(), goal.currentSavings().add(linked), goal.monthlyContribution());
        return new Item(goal, links.stream().map(Link::view).toList(),
                new Plan(goal.currentSavings(), linked, goal.monthlyContribution(), unavailable, plan));
    }

    private LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    private LocalDate targetDate(LocalDate value) {
        if (value.isBefore(LocalDate.of(1900, 1, 1)) || value.isAfter(today().plusYears(100))) {
            throw Api.invalid("Enter a target date from 1900 through the next 100 years.");
        }
        return value;
    }

    private BigDecimal rate(BigDecimal value) {
        if (value.compareTo(BigDecimal.valueOf(-100)) <= 0 || value.compareTo(BigDecimal.valueOf(100)) > 0
                || value.scale() > 4) {
            throw Api.invalid("Rates must be greater than -100 and at most 100, with up to 4 decimal places.");
        }
        return value;
    }

    private BigDecimal nonnegative(BigDecimal value) {
        var amount = Money.signed(value);
        if (amount.signum() < 0) {
            throw Api.invalid("Savings and contributions must be nonnegative.");
        }
        return amount;
    }
}
