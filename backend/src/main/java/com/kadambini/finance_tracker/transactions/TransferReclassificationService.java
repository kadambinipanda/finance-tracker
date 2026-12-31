package com.kadambini.finance_tracker.transactions;

import com.kadambini.finance_tracker.accounts.AccountService;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.BankReferences;
import com.kadambini.finance_tracker.common.Fingerprint;
import com.kadambini.finance_tracker.common.UserWriteLock;
import com.kadambini.finance_tracker.imports.StatementRuleService;
import com.kadambini.finance_tracker.transactions.LedgerService.Type;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.kadambini.finance_tracker.transactions.LedgerService.COLUMNS;

@Service
class TransferReclassificationService {
    private static final int MAX_ROWS = 5000;
    private static final int MATCH_DAYS = 3;

    record Request(@Positive long transactionId, @Positive long otherAccountId, @Size(max = 255) String matchText) {}
    record Selection(@Positive long id, @Positive Long counterpartId, @NotBlank String version) {}
    record Confirm(@NotNull @Valid Request request, @NotEmpty @Size(max = MAX_ROWS) List<@NotNull @Valid Selection> entries,
                   Boolean rememberMatch) {}
    enum Action { LINK, CREATE, REVIEW }
    record Choice(LedgerService.Entry entry, String version) {}
    record Row(LedgerService.Entry entry, LedgerService.Entry counterpart, Action action, String message, String version,
               List<Choice> alternatives) {}
    record Result(int transfers) {}
    private record Change(LedgerService.Entry entry, LedgerService.Entry counterpart) {}

    private final JdbcClient db;
    private final LedgerService ledger;
    private final AccountService accounts;
    private final UserWriteLock lock;
    private final StatementRuleService rules;

    TransferReclassificationService(JdbcClient db, LedgerService ledger, AccountService accounts, UserWriteLock lock,
                                    StatementRuleService rules) {
        this.db = db;
        this.ledger = ledger;
        this.accounts = accounts;
        this.lock = lock;
        this.rules = rules;
    }

    List<Row> preview(long user, Request request) {
        var anchor = ledger.read(user, request.transactionId());
        if (anchor.type() != Type.EXPENSE && anchor.type() != Type.INCOME) {
            throw Api.invalid("Choose an income or expense entry to reclassify.");
        }
        if (anchor.accountId() == request.otherAccountId()) {
            throw Api.invalid("Choose a different account for the other side of the transfer.");
        }
        if (accounts.byIds(user, List.of(anchor.accountId(), request.otherAccountId())).size() != 2) {
            throw Api.missing("Account");
        }

        var entries = matchingEntries(user, anchor, request.matchText());
        var peerCashType = anchor.type() == Type.EXPENSE ? Type.INCOME : Type.EXPENSE;
        var peerTransferType = peerCashType == Type.INCOME ? Type.TRANSFER_IN : Type.TRANSFER_OUT;
        var firstDate = entries.getFirst().date().minusDays(MATCH_DAYS);
        var lastDate = entries.getLast().date().plusDays(MATCH_DAYS);
        var peersByAmount = db.sql("SELECT " + COLUMNS + """
                 FROM transactions WHERE user_id = :user AND account_id = :account
                   AND type IN (:cashType, :transferType) AND txn_date BETWEEN :firstDate AND :lastDate
                   AND amount IN (:amounts)
                """).param("user", user).param("account", request.otherAccountId())
                .param("cashType", peerCashType.name()).param("transferType", peerTransferType.name())
                .param("firstDate", firstDate).param("lastDate", lastDate)
                .param("amounts", entries.stream().map(LedgerService.Entry::amount).distinct().toList())
                .query(LedgerService.Entry.class).list().stream()
                .collect(Collectors.groupingBy(LedgerService.Entry::amount));

        var proposed = entries.stream().map(entry -> decide(entry, peersByAmount.getOrDefault(entry.amount(), List.of()),
                request.otherAccountId())).toList();
        var useCount = proposed.stream().filter(row -> row.action() == Action.LINK)
                .collect(Collectors.groupingBy(row -> row.counterpart().id(), Collectors.counting()));
        return proposed.stream().map(row -> row.action() == Action.LINK && useCount.get(row.counterpart().id()) > 1
                ? review(row.entry(), "This entry matches several transactions. Choose which one to link.",
                        List.of(row.counterpart()), request.otherAccountId()) : row).toList();
    }

    private List<LedgerService.Entry> matchingEntries(long user, LedgerService.Entry anchor, String text) {
        if (text == null || text.isBlank()) return List.of(anchor);
        var phrase = text.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (phrase.length() < 4) throw Api.invalid("Enter at least four characters from the transaction description.");
        var entries = db.sql("SELECT " + COLUMNS + """
                 FROM transactions WHERE user_id = :user AND account_id = :account AND type = :type
                   AND strpos(lower(regexp_replace(description, '[[:space:]]+', ' ', 'g')), :phrase) > 0
                 ORDER BY txn_date, id LIMIT :limit
                """).param("user", user).param("account", anchor.accountId()).param("type", anchor.type().name())
                .param("phrase", phrase).param("limit", MAX_ROWS + 1).query(LedgerService.Entry.class).list();
        if (entries.size() > MAX_ROWS) throw Api.invalid("Use more specific text to review up to 5,000 transactions at a time.");
        if (entries.stream().noneMatch(entry -> entry.id() == anchor.id())) {
            throw Api.invalid("Use text from the transaction you opened.");
        }
        return entries;
    }

    private Row decide(LedgerService.Entry entry, List<LedgerService.Entry> peers, long otherAccount) {
        String reference = BankReferences.paymentIn(entry.description());
        var close = peers.stream().filter(peer -> !peer.date().isBefore(entry.date().minusDays(MATCH_DAYS))
                && !peer.date().isAfter(entry.date().plusDays(MATCH_DAYS))).toList();
        var exact = close.stream().filter(peer -> reference != null
                && reference.equals(BankReferences.paymentIn(peer.description()))).toList();
        if (exact.size() == 1 && exact.getFirst().transferGroup() == null) {
            var counterpart = exact.getFirst();
            return new Row(entry, counterpart, Action.LINK, "Link the existing entry with the same payment reference.",
                    Fingerprint.of(entry, counterpart, otherAccount), List.of());
        }
        if (!exact.isEmpty()) {
            return review(entry, "More than one entry matches, or the matching entry is already linked.", exact, otherAccount);
        }
        var possible = close.stream().filter(peer -> reference == null || BankReferences.paymentIn(peer.description()) == null).toList();
        if (!possible.isEmpty()) {
            return review(entry, "An entry has the same amount near this date. Choose it only if it belongs to this transfer.",
                    possible, otherAccount);
        }
        return new Row(entry, null, Action.CREATE, "Create the matching entry in the other account.",
                Fingerprint.of(entry, otherAccount), List.of());
    }

    private Row review(LedgerService.Entry entry, String message, List<LedgerService.Entry> candidates, long otherAccount) {
        if (candidates.stream().anyMatch(peer -> peer.transferGroup() != null)) {
            return new Row(entry, null, Action.REVIEW, "An existing transfer may already account for this entry.", null, List.of());
        }
        return new Row(entry, null, Action.REVIEW, message, null, candidates.stream()
                .map(peer -> new Choice(peer, Fingerprint.of(entry, peer, otherAccount))).toList());
    }

    @Transactional
    public Result confirm(long user, Confirm confirmation) {
        lock.acquire(user);
        var preview = preview(user, confirmation.request()).stream()
                .collect(Collectors.toMap(row -> row.entry().id(), row -> row));
        var selected = new HashSet<Long>();
        var counterparts = new HashSet<Long>();
        var changes = new ArrayList<Change>();
        for (var selection : confirmation.entries()) {
            var row = preview.get(selection.id());
            if (!selected.add(selection.id()) || row == null) {
                throw Api.conflict("The selection or a transaction changed. Preview the reclassification again.");
            }
            var choice = row.action() == Action.REVIEW
                    ? row.alternatives().stream().filter(alternative -> Objects.equals(alternative.entry().id(), selection.counterpartId()))
                            .findFirst().orElseThrow(() -> Api.conflict("Choose a valid matching entry in the preview."))
                    : new Choice(row.counterpart(), row.version());
            if (!Objects.equals(choice.version(), selection.version())
                    || !Objects.equals(choice.entry() == null ? null : choice.entry().id(), selection.counterpartId())) {
                throw Api.conflict("A transaction changed. Preview the reclassification again.");
            }
            if (choice.entry() != null && !counterparts.add(choice.entry().id())) {
                throw Api.conflict("Choose a different matching entry for each transfer.");
            }
            changes.add(new Change(row.entry(), choice.entry()));
        }
        for (var change : changes) {
            var bankReference = BankReferences.paymentIn(change.entry().description());
            if (bankReference == null && change.counterpart() != null) {
                bankReference = BankReferences.paymentIn(change.counterpart().description());
            }
            var reference = bankReference == null ? null : Fingerprint.of("bank reference", bankReference);
            ledger.reclassify(user, change.entry(), confirmation.request().otherAccountId(), change.counterpart(), reference);
        }
        if (Boolean.TRUE.equals(confirmation.rememberMatch())) {
            rules.rememberTransfer(user, confirmation.request().otherAccountId(), confirmation.request().matchText());
        }
        return new Result(changes.size());
    }
}
