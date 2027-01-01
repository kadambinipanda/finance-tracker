package com.kadambini.finance_tracker;

import com.kadambini.finance_tracker.portfolio.AmfiDirectory;
import com.kadambini.finance_tracker.portfolio.InstrumentService;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class FinanceTrackerApiTests {
    private static final String API = "/api/v1";
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String MONTH = "2026-01";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;
    @MockitoSpyBean AmfiDirectory amfi;

    record Person(long id, String email, String token) {}

    @Test
    void registersNormalizesAndProtectsTheApi() throws Exception {
        String email = email();
        assertEquals(0, db.sql("SELECT COUNT(*) FROM users WHERE email = :email")
                .param("email", email).query(Integer.class).single());
        send(post(API + "/auth/register"), null, Map.of("email", " " + email.toUpperCase(java.util.Locale.ROOT) + " ",
                "password", PASSWORD)).andExpect(status().isCreated()).andExpect(jsonPath("$.email").value(email));
        var hash = db.sql("SELECT password_hash FROM users WHERE email = :email").param("email", email)
                .query(String.class).single();
        assertTrue(hash.startsWith("$2"));
        assertNotEquals(PASSWORD, hash);
        send(post(API + "/auth/register"), null, Map.of("email", email, "password", PASSWORD))
                .andExpect(status().isConflict()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        send(post(API + "/auth/register"), null, Map.of("email", email(), "password", "short")).andExpect(status().isBadRequest());
        send(post(API + "/auth/login"), null, Map.of("email", email, "password", "incorrect")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/accounts")).andExpect(status().isUnauthorized());
        String token = login(email);
        mvc.perform(get(API + "/openapi").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paths['/api/v1/dashboard/summary']").exists());
    }

    @Test
    void serializesConcurrentRegistrationThroughTheUniqueEmailConstraint() throws Exception {
        String email = email();
        assertEquals(0, db.sql("SELECT COUNT(*) FROM users WHERE email = :email")
                .param("email", email).query(Integer.class).single());
        var start = new CountDownLatch(1);
        var body = Map.of("email", email, "password", PASSWORD);
        try (var requests = Executors.newFixedThreadPool(2)) {
            var call = (java.util.concurrent.Callable<Integer>) () -> {
                start.await();
                return send(post(API + "/auth/register"), null, body).andReturn().getResponse().getStatus();
            };
            var first = requests.submit(call);
            var second = requests.submit(call);
            start.countDown();
            assertEquals(List.of(201, 409), java.util.stream.Stream.of(first.get(), second.get()).sorted().toList());
        }
        assertEquals(1, db.sql("SELECT COUNT(*) FROM users WHERE email = :email")
                .param("email", email).query(Integer.class).single());
    }

    @Test
    void storesAndEditsStatementIdentifiersOnTheOwnersAccounts() throws Exception {
        var owner = person();
        var other = person();
        assertEquals(0, count("accounts", owner.id()));
        var body = Map.of("name", "Bank", "type", "BANK", "openingBalance", "10");
        var submittedIds = new java.util.HashMap<String, Object>(body);
        submittedIds.put("upiIds", List.of(" Owner.Primary@Bank ", "owner.primary@bank", "owner@otherbank"));
        submittedIds.put("accountNumbers", List.of(" 0000123456 ", "XXXX3456", "0000123456"));
        String accounts = API + "/accounts";
        var created = read(send(post(accounts), owner, submittedIds).andExpect(status().isCreated()));
        long id = created.get("id").asLong();
        String account = accounts + "/" + id;

        String stored = "SELECT array_to_string(upi_ids, ',') FROM accounts WHERE id = :id AND user_id = :user";
        String storedNumbers = "SELECT array_to_string(account_numbers, ',') FROM accounts WHERE id = :id AND user_id = :user";
        String expected = "owner.primary@bank,owner@otherbank";
        assertEquals(expected, db.sql(stored).param("id", id).param("user", owner.id()).query(String.class).single());
        assertEquals("0000123456,xxxx3456", db.sql(storedNumbers).param("id", id).param("user", owner.id()).query(String.class).single());
        send(get(accounts), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].upiIds[0]").value("owner.primary@bank"))
                .andExpect(jsonPath("$.items[0].upiIds[1]").value("owner@otherbank"))
                .andExpect(jsonPath("$.items[0].accountNumbers[0]").value("0000123456"))
                .andExpect(jsonPath("$.items[0].accountNumbers[1]").value("xxxx3456"));
        send(get(account), other, null).andExpect(status().isNotFound());
        send(put(account), other, submittedIds).andExpect(status().isNotFound());
        send(put(account), owner, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.upiIds.length()").value(2)).andExpect(jsonPath("$.accountNumbers.length()").value(2));
        submittedIds.put("upiIds", List.of("not-a-upi-id"));
        send(put(account), owner, submittedIds).andExpect(status().isBadRequest());
        assertEquals(expected, db.sql(stored).param("id", id).param("user", owner.id()).query(String.class).single());

        submittedIds.put("upiIds", List.of());
        submittedIds.put("accountNumbers", List.of("3456"));
        send(put(account), owner, submittedIds).andExpect(status().isBadRequest());
        assertEquals("0000123456,xxxx3456", db.sql(storedNumbers).param("id", id).param("user", owner.id()).query(String.class).single());
        submittedIds.put("accountNumbers", List.of());
        send(put(account), owner, submittedIds).andExpect(status().isOk())
                .andExpect(jsonPath("$.upiIds").isEmpty()).andExpect(jsonPath("$.accountNumbers").isEmpty());
        assertEquals("", db.sql(stored).param("id", id).param("user", owner.id()).query(String.class).single());
        assertEquals("", db.sql(storedNumbers).param("id", id).param("user", owner.id()).query(String.class).single());
        long legacy = account(owner, "Existing account", "0");
        assertEquals("", db.sql(stored).param("id", legacy).param("user", owner.id()).query(String.class).single());
        assertEquals("", db.sql(storedNumbers).param("id", legacy).param("user", owner.id()).query(String.class).single());
    }

    @Test
    void savesTransfersAndAuditsEditsWhileKeepingBalancesAndBudgetsScoped() throws Exception {
        var owner = person();
        var other = person();
        long bank = account(owner, "Bank", "1000");
        long cash = account(owner, "Cash", "10");
        long foreign = account(other, "Other", "3000");
        long category = category("Groceries");
        long customCategory = read(send(post(API + "/categories"), owner, Map.of("name", "Private", "type", "EXPENSE"))
                .andExpect(status().isCreated())).get("id").asLong();
        mvc.perform(get(API + "/categories?size=100").header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[?(@.id == " + customCategory + ")]").isEmpty());
        send(post(API + "/accounts"), owner, Map.of("name", "Bank", "type", "BANK", "openingBalance", "0"))
                .andExpect(status().isConflict());
        send(get(API + "/accounts/" + bank), other, null).andExpect(status().isNotFound());
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        send(post(API + "/transactions"), owner, cashRow(foreign, category, "20")).andExpect(status().isNotFound());
        send(post(API + "/transactions"), other, cashRow(foreign, customCategory, "20")).andExpect(status().isNotFound());
        var saved = read(send(post(API + "/transactions"), owner, cashRow(bank, category, "80"))
                .andExpect(status().isCreated()));
        long transaction = saved.get("id").asLong();
        assertAmount("80.0000", db.sql("SELECT amount FROM transactions WHERE id = :id")
                .param("id", transaction).query(BigDecimal.class).single());

        assertEquals(0, count("budgets", owner.id()));
        var budget = read(send(post(API + "/budgets"), owner,
                Map.of("categoryId", category, "month", MONTH, "limitAmount", "100")).andExpect(status().isCreated()));
        assertEquals(1, count("budgets", owner.id()));
        send(put(API + "/budgets/" + budget.get("id").asLong()), other,
                Map.of("categoryId", category, "month", MONTH, "limitAmount", "150")).andExpect(status().isNotFound());
        send(get(API + "/budgets/status?month=" + MONTH), owner, null)
                .andExpect(jsonPath("$[0].status").value("NEAR_LIMIT"));
        send(get(API + "/budgets/status?month=" + MONTH), other, null).andExpect(jsonPath("$").isEmpty());

        assertEquals(0, db.sql("SELECT COUNT(*) FROM transactions WHERE user_id = :user AND transfer_group IS NOT NULL")
                .param("user", owner.id()).query(Integer.class).single());
        var transfer = read(send(post(API + "/transactions/transfers"), owner, Map.of("fromAccountId", bank,
                "toAccountId", cash, "amount", "120", "date", "2026-01-07", "description", "ATM"))
                .andExpect(status().isCreated()));
        var group = transfer.get(0).get("transferGroup").asText();
        assertEquals(group, transfer.get(1).get("transferGroup").asText());
        assertEquals(3, count("transactions", owner.id()));
        send(get(API + "/transactions?from=2026-01-01&to=2026-01-31&search=groceries&size=1"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        send(get(API + "/dashboard/summary?month=" + MONTH), other, null)
                .andExpect(jsonPath("$.expenses").value("0.0000")).andExpect(jsonPath("$.netWorth").value("3000.0000"));
        send(get(API + "/transactions/transfers/" + group), other, null).andExpect(status().isNotFound());
        send(get(API + "/accounts/" + bank), owner, null).andExpect(jsonPath("$.currentBalance").value("800.0000"));
        send(get(API + "/accounts/" + cash), owner, null).andExpect(jsonPath("$.currentBalance").value("130.0000"));
        send(get(API + "/dashboard/summary?month=" + MONTH), owner, null)
                .andExpect(jsonPath("$.expenses").value("80.0000")).andExpect(jsonPath("$.netWorth").value("930.0000"));

        send(put(API + "/transactions/" + transaction), other, cashRow(foreign, category, "120"))
                .andExpect(status().isNotFound());
        send(put(API + "/transactions/" + transaction), owner, cashRow(bank, category, "120"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.amount").value("120.0000"));
        assertEquals("80.0000", db.sql("SELECT before_state->>'amount' FROM transaction_audit WHERE transaction_id = :id")
                .param("id", transaction).query(String.class).single());
        send(get(API + "/budgets/status?month=" + MONTH), owner, null).andExpect(jsonPath("$[0].status").value("OVER"));
        assertAmount("120.0000", db.sql("SELECT amount FROM transactions WHERE id = :id")
                .param("id", transaction).query(BigDecimal.class).single());
        send(delete(API + "/transactions/" + transaction), owner, null).andExpect(status().isNoContent());
        assertEquals(2, count("transactions", owner.id()));
        assertEquals(2, count("transaction_audit", owner.id()));
        send(delete(API + "/transactions/" + transfer.get(0).get("id").asLong()), owner, null).andExpect(status().isNoContent());
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(4, count("transaction_audit", owner.id()));
        assertEquals(0, count("transactions", other.id()));
    }

    @Test
    void isolatesGoalPlansAndPricesAndKeepsSimulationsReadOnly() throws Exception {
        var first = person();
        var second = person();
        long account = account(first, "Goal savings", "600");
        assertEquals(0, count("goals", first.id()));
        assertEquals(0, count("goal_allocations", first.id()));
        String future = LocalDate.now(ZoneOffset.UTC).plusYears(1).toString();
        var input = Map.of("name", "Emergency", "targetAmount", "1000", "targetDate", future, "expectedReturn", "0",
                "inflationRate", "0", "priority", "HIGH", "status", "ACTIVE", "currentSavings", "100",
                "monthlyContribution", "40", "allocations", List.of(Map.of("accountId", account, "percent", "50")));
        long goal = read(send(post(API + "/goals"), first, input).andExpect(status().isCreated())
                .andExpect(jsonPath("$.plan.linkedSavings").value("300.0000"))).get("goal").get("id").asLong();
        assertEquals(1, count("goals", first.id()));
        assertEquals(1, count("goal_allocations", first.id()));
        send(get(API + "/goals/" + goal + "/plan"), second, null).andExpect(status().isNotFound());
        send(post(API + "/goals/simulate"), second, Map.of("goalId", goal)).andExpect(status().isNotFound());
        assertAmount("1000", db.sql("SELECT target_amount FROM goals WHERE id = :id").param("id", goal).query(BigDecimal.class).single());
        send(post(API + "/goals/simulate"), first, Map.of("goalId", goal, "targetAmount", "1800"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.calculation.inflatedTarget").value("1800.0000"));
        assertAmount("1000", db.sql("SELECT target_amount FROM goals WHERE id = :id").param("id", goal).query(BigDecimal.class).single());

        long instrument = stock(first, "TEST" + UUID.randomUUID().toString().substring(0, 8));
        assertEquals(0, count("investment_transactions", first.id()));
        assertEquals(0, count("manual_stock_prices", first.id()));
        send(post(API + "/investments"), first, Map.of("instrumentId", instrument, "type", "BUY",
                "date", "2026-01-03", "units", "10", "price", "100", "fees", "1")).andExpect(status().isCreated());
        assertEquals(1, count("investment_transactions", first.id()));
        send(post(API + "/prices"), first, Map.of("instrumentId", instrument, "date", "2026-01-04", "price", "120"))
                .andExpect(status().isCreated());
        assertEquals(1, count("manual_stock_prices", first.id()));
        send(post(API + "/investments"), second, Map.of("instrumentId", instrument, "type", "BUY",
                "date", "2026-01-03", "units", "5", "price", "100", "fees", "0")).andExpect(status().isCreated());
        send(get(API + "/portfolio/holdings"), first, null).andExpect(jsonPath("$.items[0].currentValue").value("1200.0000"));
        send(get(API + "/portfolio/summary"), second, null).andExpect(jsonPath("$.currentValue").value("0.0000"))
                .andExpect(jsonPath("$.missingPrices").value(1));
        assertEquals(0, db.sql("SELECT COUNT(*) FROM price_history WHERE instrument_id = :id")
                .param("id", instrument).query(Integer.class).single());
        db.sql("INSERT INTO price_history (instrument_id, price_date, price) VALUES (:id, DATE '2026-01-04', 110)")
                .param("id", instrument).update();
        send(get(API + "/portfolio/holdings"), first, null).andExpect(jsonPath("$.items[0].currentValue").value("1200.0000"));
        send(get(API + "/portfolio/holdings"), second, null).andExpect(jsonPath("$.items[0].currentValue").value("550.0000"));
        db.sql("INSERT INTO price_history (instrument_id, price_date, price) VALUES (:id, DATE '2026-01-05', 125)")
                .param("id", instrument).update();
        send(get(API + "/portfolio/holdings"), first, null).andExpect(jsonPath("$.items[0].priceDate").value("2026-01-05"))
                .andExpect(jsonPath("$.items[0].currentValue").value("1250.0000"));
        assertEquals(0, count("target_allocations", first.id()));
        send(put(API + "/portfolio/targets"), first, Map.of("targets",
                List.of(Map.of("assetClass", "EQUITY", "targetPercent", "75", "driftThreshold", "5"),
                        Map.of("assetClass", "DEBT", "targetPercent", "25", "driftThreshold", "5"))))
                .andExpect(status().isOk());
        assertEquals(2, count("target_allocations", first.id()));
        send(get(API + "/portfolio/targets"), second, null).andExpect(jsonPath("$").isEmpty());
        send(get(API + "/portfolio/allocation"), first, null).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].assetClass").value("DEBT"))
                .andExpect(jsonPath("$[0].drifted").value(true));
        send(get(API + "/portfolio/rebalance"), first, null).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].amount").value("312.5000"))
                .andExpect(jsonPath("$[1].amount").value("-312.5000"));
        send(get(API + "/portfolio/rebalance").param("newMoney", "100"), first, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].assetClass").value("DEBT"))
                .andExpect(jsonPath("$[0].amount").value("100.0000"));
    }

    @Test
    void previewsAndCommitsCashAndBrokerFilesWithoutDuplicates() throws Exception {
        var owner = person();
        var other = person();
        long account = account(owner, "Import account", "0");
        assertEquals(0, count("import_batches", owner.id()));
        assertEquals(0, count("transactions", owner.id()));
        var cash = Map.of("source", "GENERIC", "csv", "Date,Amount,Description\n2026-01-09,-50,\"Tea, milk\"\ninvalid,-20,bad\n",
                "mapping", Map.of("date", "Date", "amount", "Amount", "description", "Description"),
                "accountId", account, "expenseCategoryId", category("Groceries"));
        long batch = read(send(post(API + "/imports"), owner, cash).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rows[0].state").value("READY")).andExpect(jsonPath("$.rows[1].state").value("ERROR")))
                .get("batch").get("id").asLong();
        assertEquals(1, count("import_batches", owner.id()));
        assertEquals(1, count("import_previews", owner.id()));
        assertEquals(0, count("transactions", owner.id()));
        send(post(API + "/imports/" + batch + "/commit"), other, null).andExpect(status().isNotFound());
        send(post(API + "/imports/" + batch + "/commit"), owner, null).andExpect(jsonPath("$.importedRows").value(1));
        assertEquals(1, count("transactions", owner.id()));
        assertEquals(0, count("import_previews", owner.id()));
        assertEquals(batch, db.sql("SELECT import_batch_id FROM transactions WHERE user_id = :user")
                .param("user", owner.id()).query(Long.class).single());
        send(post(API + "/imports/" + batch + "/commit"), owner, null).andExpect(status().isConflict());
        send(post(API + "/imports"), owner, cash).andExpect(jsonPath("$.rows[0].state").value("DUPLICATE"));

        String code = "BROKER" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        long instrument = stock(owner, code);
        var brokerCsv = "symbol,trade_date,trade_type,quantity,price,exchange,trade_id\n"
                + code + ",2026-01-06,buy,2,100,NSE,123\n" + code + ",2026-01-06,buy,2,100,NSE,124\n";
        var mapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "ZERODHA", "csv", brokerCsv)))
                .get("suggested");
        var broker = Map.of("source", "ZERODHA", "csv", brokerCsv, "mapping", mapping);
        assertEquals(0, count("investment_transactions", owner.id()));
        long brokerBatch = read(send(post(API + "/imports"), owner, broker).andExpect(status().isCreated()))
                .get("batch").get("id").asLong();
        assertEquals(0, count("investment_transactions", owner.id()));
        send(post(API + "/imports/" + brokerBatch + "/commit"), owner, null).andExpect(jsonPath("$.importedRows").value(2));
        assertEquals(2, db.sql("SELECT COUNT(*) FROM investment_transactions WHERE user_id = :user AND instrument_id = :id")
                .param("user", owner.id()).param("id", instrument).query(Integer.class).single());
        send(post(API + "/imports"), owner, broker).andExpect(jsonPath("$.batch.duplicateRows").value(2));
        var growwCsv = "Stock Symbol,Order Date,Buy/Sell,Executed Quantity,Average Price,Exchange,Order ID,Status\n"
                + code + ",06/01/2026,BUY,3,101,NSE,G001,COMPLETED\n";
        var growwMapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "GROWW", "csv", growwCsv)))
                .get("suggested");
        send(post(API + "/imports"), owner, Map.of("source", "GROWW", "csv", growwCsv, "mapping", growwMapping))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].state").value("READY"));
    }

    @Test
    void addsMissingBrokerInstrumentsOnlyOnCommitAndSkipsARepeatedPreview() throws Exception {
        var owner = person();
        String code = "AUTO" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        String schemeCode = "2026004321";
        var snapshot = mock(AmfiDirectory.Snapshot.class);
        when(snapshot.byIdentifier("INF000000001")).thenReturn(List.of(new AmfiDirectory.Scheme(schemeCode,
                "Fixture Equity Fund - Direct - Growth", InstrumentService.AssetClass.EQUITY)));
        doReturn(snapshot).when(amfi).snapshot();
        String catalogueCount = "SELECT COUNT(*) FROM instruments WHERE code IN (:codes)";
        var codes = List.of(schemeCode, code);
        assertEquals(0, db.sql(catalogueCount).param("codes", codes).query(Integer.class).single());
        assertEquals(0, count("investment_transactions", owner.id()));

        String csv = "symbol,isin,trade_date,trade_type,quantity,price,exchange,trade_id\n"
                + code + ",,2026-01-06,buy,2,100,NSE,T1\n"
                + "Fixture Equity Fund - Direct,INF000000001,2026-01-06,buy,3,22,,T2\n"
                + "Unknown Scheme,INF000000099,2026-01-06,buy,3,22,,T3\n";
        var mapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "ZERODHA", "csv", csv))
                .andExpect(status().isOk()).andExpect(jsonPath("$.suggested.isin").value("isin"))).get("suggested");
        var request = Map.of("source", "ZERODHA", "csv", csv, "mapping", mapping);
        var first = read(send(post(API + "/imports"), owner, request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rows[0].newInstrument.exchange").value("NSE"))
                .andExpect(jsonPath("$.rows[1].newInstrument.code").value(schemeCode))
                .andExpect(jsonPath("$.rows[2].state").value("ERROR"))).get("batch").get("id").asLong();
        var second = read(send(post(API + "/imports"), owner, request).andExpect(status().isCreated())).get("batch").get("id").asLong();
        assertEquals(0, db.sql(catalogueCount).param("codes", codes).query(Integer.class).single());
        assertEquals(0, count("investment_transactions", owner.id()));

        send(post(API + "/imports/" + first + "/commit"), owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(2));
        send(post(API + "/imports/" + second + "/commit"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.importedRows").value(0)).andExpect(jsonPath("$.duplicateRows").value(2));
        assertEquals(2, db.sql(catalogueCount).param("codes", codes).query(Integer.class).single());
        assertEquals(2, count("investment_transactions", owner.id()));
        send(get(API + "/portfolio/holdings"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
    }

    @Test
    void importsZerodhaXlsxWithReportHeadingsAndDeduplicatesTheSameCsv() throws Exception {
        var owner = person();
        var code = "XLSX" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(java.util.Locale.ROOT);
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, count("import_batches", owner.id()));
        var headers = List.of("symbol", "trade_date", "trade_type", "quantity", "price", "exchange", "trade_id");
        MockMultipartFile file;
        try (var book = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var equity = book.createSheet("Equity");
            equity.createRow(0).createCell(0).setCellValue("Tradebook");
            equity.createRow(4).createCell(1).setCellValue("Client account metadata");
            var header = equity.createRow(14);
            for (int index = 0; index < headers.size(); index++) header.createCell(index).setCellValue(headers.get(index));
            var trade = equity.createRow(16);
            trade.createCell(0).setCellValue(code);
            var date = trade.createCell(1);
            date.setCellValue(LocalDate.of(2026, 1, 5));
            var style = book.createCellStyle();
            style.setDataFormat(book.createDataFormat().getFormat("dd/mm/yyyy"));
            date.setCellStyle(style);
            trade.createCell(2).setCellValue("buy");
            trade.createCell(3).setCellValue(2);
            trade.createCell(4).setCellValue(100.123456);
            trade.createCell(5).setCellValue("NSE");
            trade.createCell(6).setCellValue("001234567890123456");
            book.write(bytes);
            file = new MockMultipartFile("file", "tradebook.xlsx", null, bytes.toByteArray());
        }
        var workbook = read(mvc.perform(multipart(API + "/imports/spreadsheet/mapping").file(file).param("source", "ZERODHA")
                .header("Authorization", "Bearer " + owner.token())).andExpect(status().isOk())
                .andExpect(jsonPath("$.sheets[0].name").value("Equity"))
                .andExpect(jsonPath("$.rowNumbers[0]").value(17))
                .andExpect(jsonPath("$.mapping.suggested.externalId").value("trade_id")));
        assertEquals(0, count("import_batches", owner.id()));
        var mapping = workbook.get("mapping").get("suggested");
        var preview = read(send(post(API + "/imports"), owner,
                Map.of("source", "ZERODHA", "csv", workbook.get("csv").asText(), "mapping", mapping))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].state").value("READY"))
                .andExpect(jsonPath("$.rows[0].investment.date").value("2026-01-05")));
        assertEquals(0, count("investment_transactions", owner.id()));
        var batch = preview.get("batch").get("id").asLong();
        send(post(API + "/imports/" + batch + "/commit"), owner, null).andExpect(jsonPath("$.importedRows").value(1));
        assertEquals(new BigDecimal("100.123456"), db.sql("SELECT price FROM investment_transactions WHERE user_id = :user")
                .param("user", owner.id()).query(BigDecimal.class).single());
        var originalCsv = String.join(",", headers) + "\n" + code + ",2026-01-05,buy,2,100.123456,NSE,001234567890123456\n";
        send(post(API + "/imports"), owner, Map.of("source", "ZERODHA", "csv", originalCsv, "mapping", mapping))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.batch.duplicateRows").value(1));
    }

    @Test
    void selectsAndImportsOneGrowwXlsTradeWorksheet() throws Exception {
        var owner = person();
        var code = "XLS" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(java.util.Locale.ROOT);
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, count("import_batches", owner.id()));
        MockMultipartFile file;
        try (var book = new HSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            book.createSheet("Summary").createRow(0).createCell(0).setCellValue("Orders report");
            for (var name : List.of("First trades", "Second trades")) {
                var sheet = book.createSheet(name);
                var headers = List.of("Stock Symbol", "Order Date", "Buy/Sell", "Executed Quantity", "Average Price", "Order ID", "Status");
                var header = sheet.createRow(1);
                for (int index = 0; index < headers.size(); index++) header.createCell(index).setCellValue(headers.get(index));
                var cells = List.of(code, "06/01/2026", "BUY", "2", "95.2500", name, "COMPLETED");
                var row = sheet.createRow(2);
                for (int index = 0; index < cells.size(); index++) row.createCell(index).setCellValue(cells.get(index));
            }
            book.write(bytes);
            file = new MockMultipartFile("file", "orders.xls", null, bytes.toByteArray());
        }
        var endpoint = API + "/imports/spreadsheet/mapping";
        mvc.perform(multipart(endpoint).file(file).param("source", "GROWW").header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sheets.length()").value(2))
                .andExpect(jsonPath("$.sheet").doesNotExist()).andExpect(jsonPath("$.csv").doesNotExist());
        var result = read(mvc.perform(multipart(endpoint).file(file).param("source", "GROWW").param("sheet", "2")
                .header("Authorization", "Bearer " + owner.token())).andExpect(status().isOk())
                .andExpect(jsonPath("$.sheet").value(2)).andExpect(jsonPath("$.rowNumbers[0]").value(3)));
        assertTrue(result.get("csv").asText().contains("Second trades"));
        assertFalse(result.get("csv").asText().contains("First trades"));
        var preview = read(send(post(API + "/imports"), owner, Map.of("source", "GROWW", "csv", result.get("csv").asText(),
                "mapping", result.get("mapping").get("suggested"), "stockExchange", "NSE"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].state").value("READY")));
        var batch = preview.get("batch").get("id").asLong();
        assertEquals(0, count("investment_transactions", owner.id()));
        send(post(API + "/imports/" + batch + "/commit"), owner, null).andExpect(jsonPath("$.importedRows").value(1));
        assertEquals(1, count("investment_transactions", owner.id()));
    }

    @Test
    void importsZerodhaExternalEquityWithoutInventingAnExecutionExchange() throws Exception {
        var owner = person();
        String code = "EXTERNAL" + UUID.randomUUID().toString().substring(0, 8);
        long instrument = stock(owner, code);
        assertEquals(0, count("investment_transactions", owner.id()));
        String csv = "Symbol,Exchange,Segment,Trade Date,Trade Type,Quantity,Price,Trade ID,expiry_date\n"
                + code + ",UNKNOWN,EQ,2025-09-12,buy,2,134.10,EXT1\n";
        var mapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "ZERODHA", "csv", csv))).get("suggested");
        var request = Map.of("source", "ZERODHA", "csv", csv, "mapping", mapping);
        var preview = read(send(post(API + "/imports"), owner, request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rows[0].state").value("READY")));
        long batch = preview.get("batch").get("id").asLong();
        send(post(API + "/imports/" + batch + "/commit"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(1));
        assertEquals(1, count("investment_transactions", owner.id()));
        assertEquals(instrument, db.sql("SELECT instrument_id FROM investment_transactions WHERE user_id = :user AND execution_exchange IS NULL")
                .param("user", owner.id()).query(Long.class).single());
        send(post(API + "/imports"), owner, request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.batch.duplicateRows").value(1));
    }

    @Test
    void identifiesIntradayEvidenceAndAppliesOnlyMatchesForTheSignedInUser() throws Exception {
        var owner = person();
        var other = person();
        assertEquals(0, count("investment_transactions", owner.id()));
        importVerifiedEquity(owner, """
                EXAMPLE,INE000A01001,NSE,2025-11-28,BUY,1,120,A1
                EXAMPLE,INE000A01001,NSE,2025-11-28,SELL,1,115,A2
                """, 2);
        assertEquals(2, count("investment_transactions", owner.id()));
        assertEquals(0, count("stock_intraday_matches", owner.id()));
        var workbook = reconciliationWorkbook(List.of(
                List.of("Equity - Intraday"),
                List.of("Symbol", "ISIN", "Entry Date", "Exit Date", "Quantity", "Buy Value", "Sell Value"),
                List.of("EXAMPLE", "INE000A01001", "2025-11-28", "2025-11-28", "1", "120.00", "115.00"),
                List.of(),
                List.of("Equity - Short Term"),
                List.of("Symbol", "ISIN", "Entry Date", "Exit Date", "Quantity", "Buy Value", "Sell Value"),
                List.of("EXAMPLE", "INE000A01001", "2025-11-28", "2025-11-28", "1", "120.00", "115.00")));
        String path = API + "/portfolio/reconciliation";
        var review = read(send(multipart(path + "/preview").file(workbook), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("TAX_PNL"))
                .andExpect(jsonPath("$.ready").value(1)).andExpect(jsonPath("$.rows.length()").value(1)));
        String revision = review.get("revision").asText();
        send(multipart(path + "/apply").file(workbook).param("revision", revision), other, null)
                .andExpect(status().isConflict());
        assertEquals(0, count("stock_intraday_matches", owner.id()));
        send(multipart(path + "/apply").file(workbook).param("revision", revision), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.intradayMatches").value(1));
        assertEquals(1, count("stock_intraday_matches", owner.id()));
        assertEquals(0, count("stock_intraday_matches", other.id()));
        send(multipart(path + "/apply").file(workbook).param("revision", revision), owner, null).andExpect(status().isConflict());
        send(multipart(path + "/preview").file(workbook), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].state").value("MATCHED"));
        send(get(API + "/portfolio/tax?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.reviews").isEmpty())
                .andExpect(jsonPath("$.intradayGain").value("-5.0000"))
                .andExpect(jsonPath("$.shortTermGain").value("0.0000"));
    }

    @Test
    void reconcilesOnlyHoldingsThatAgreeWithVerifiedActionsAndImportedCost() throws Exception {
        var owner = person();
        assertEquals(0, count("investment_transactions", owner.id()));
        importVerifiedEquity(owner, """
                BAJFINANCE,INE296A01024,BSE,2025-01-02,BUY,1,1000,B1
                BAJFINANCE,INE296A01032,NSE,2025-08-01,BUY,2,100,B2
                HDFCBANK,INE040A01034,NSE,2025-01-05,BUY,3,200,H1
                """, 3);
        assertEquals(3, count("investment_transactions", owner.id()));
        assertEquals(0, count("stock_corporate_actions", owner.id()));
        var workbook = reconciliationWorkbook(List.of(
                List.of("Equity Holdings Statement as on 2025-12-31"),
                List.of(),
                List.of("Symbol", "ISIN", "Quantity Available", "Quantity Discrepant", "Quantity Pledged (Margin)",
                        "Quantity Pledged (Loan)", "Average Price"),
                List.of("BAJFINANCE", "INE296A01032", "12", "0", "0", "0", "100"),
                List.of("HDFCBANK", "INE040A01034", "6", "0", "0", "0", "105")));
        String path = API + "/portfolio/reconciliation";
        var review = read(send(multipart(path + "/preview").file(workbook), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("HOLDINGS"))
                .andExpect(jsonPath("$.ready").value(1)).andExpect(jsonPath("$.rows[0].state").value("READY"))
                .andExpect(jsonPath("$.rows[1].state").value("REVIEW")));
        assertEquals(0, count("stock_corporate_actions", owner.id()));
        send(multipart(path + "/apply").file(workbook).param("revision", review.get("revision").asText()), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.corporateActions").value(1));
        assertEquals(1, count("stock_corporate_actions", owner.id()));
        assertEquals(3, count("investment_transactions", owner.id()));
        send(multipart(path + "/preview").file(workbook), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.ready").value(0)).andExpect(jsonPath("$.rows[0].state").value("MATCHED"));
    }

    private MockMultipartFile reconciliationWorkbook(List<List<String>> rows) throws Exception {
        try (var workbook = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Report");
            for (int i = 0; i < rows.size(); i++) {
                var row = sheet.createRow(i);
                for (int j = 0; j < rows.get(i).size(); j++) row.createCell(j + 1).setCellValue(rows.get(i).get(j));
            }
            workbook.write(bytes);
            return new MockMultipartFile("file", "zerodha-report.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes.toByteArray());
        }
    }

    private void importVerifiedEquity(Person owner, String rows, int count) throws Exception {
        String csv = "Symbol,ISIN,Exchange,Trade Date,Trade Type,Quantity,Price,Trade ID\n" + rows;
        var mapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "ZERODHA", "csv", csv))).get("suggested");
        var batch = read(send(post(API + "/imports"), owner, Map.of("source", "ZERODHA", "csv", csv, "mapping", mapping))
                .andExpect(status().isCreated())).get("batch").get("id").asLong();
        send(post(API + "/imports/" + batch + "/commit"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(count));
    }

    @Test
    void keepsVerifiedIntradayExecutionsOutOfDeliveryLots() throws Exception {
        var owner = person();
        var code = "INTRA" + UUID.randomUUID().toString().substring(0, 8);
        long instrument = stock(owner, code);
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, count("stock_intraday_matches", owner.id()));
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument, "type", "BUY",
                "date", "2025-11-27", "units", "1", "price", "100", "fees", "0")).andExpect(status().isCreated());
        long intradayBuy = read(send(post(API + "/investments"), owner, Map.of("instrumentId", instrument,
                "type", "BUY", "date", "2025-11-28", "units", "1", "price", "120", "fees", "0"))
                .andExpect(status().isCreated())).get("id").asLong();
        long intradaySale = read(send(post(API + "/investments"), owner, Map.of("instrumentId", instrument,
                "type", "SELL", "date", "2025-11-28", "units", "1", "price", "115", "fees", "0"))
                .andExpect(status().isCreated())).get("id").asLong();
        assertEquals(3, count("investment_transactions", owner.id()));
        db.sql("INSERT INTO stock_intraday_matches (user_id, purchase_id, sale_id) VALUES (:user, :buy, :sale)")
                .param("user", owner.id()).param("buy", intradayBuy).param("sale", intradaySale).update();
        assertEquals(1, count("stock_intraday_matches", owner.id()));
        send(get(API + "/portfolio/holdings"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].units").value("1.000000"))
                .andExpect(jsonPath("$.items[0].costBasis").value("100.0000"));
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument,
                "type", "SELL", "date", "2026-01-05", "units", "1", "price", "140", "fees", "0")).andExpect(status().isCreated());
        assertEquals(4, count("investment_transactions", owner.id()));
        send(get(API + "/portfolio/tax?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.reviews").isEmpty())
                .andExpect(jsonPath("$.lots[0].term").value("INTRADAY"))
                .andExpect(jsonPath("$.lots[1].bought").value("2025-11-27"))
                .andExpect(jsonPath("$.intradayGain").value("-5.0000"))
                .andExpect(jsonPath("$.shortTermGain").value("40.0000"));
        send(post(API + "/portfolio/tax/estimate"), owner, Map.of("year", 2025, "regime", "NEW",
                "otherTaxableIncome", "800000", "confirmed", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.shortTermTax").value("8.0000"));
    }

    @Test
    void valuesSplitAndBonusSharesWithoutRewritingTrades() throws Exception {
        var owner = person();
        var other = person();
        String code = "ACTION" + UUID.randomUUID().toString().substring(0, 8);
        long current = stock(owner, code);
        long legacy = read(send(post(API + "/instruments"), owner,
                Map.of("type", "STOCK", "code", code, "name", "Example Equity", "exchange", "BSE", "assetClass", "EQUITY"))
                .andExpect(status().isCreated())).get("id").asLong();
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, count("stock_corporate_actions", owner.id()));
        send(post(API + "/investments"), owner, Map.of("instrumentId", legacy, "type", "BUY", "date", "2025-03-01",
                "units", "3", "price", "100", "fees", "0")).andExpect(status().isCreated());
        send(post(API + "/investments"), other, Map.of("instrumentId", legacy, "type", "BUY", "date", "2025-03-01",
                "units", "3", "price", "100", "fees", "0")).andExpect(status().isCreated());
        db.sql("""
                INSERT INTO stock_corporate_actions
                    (user_id, legacy_instrument_id, current_instrument_id, effective_date, split_ratio, bonus_date, bonus_per_share)
                VALUES (:user, :legacy, :current, DATE '2025-06-16', 2, DATE '2025-06-17', 4)
                """).param("user", owner.id()).param("legacy", legacy).param("current", current).update();
        assertEquals(1, count("stock_corporate_actions", owner.id()));
        send(post(API + "/investments"), owner, Map.of("instrumentId", current, "type", "BUY", "date", "2025-08-01",
                "units", "13", "price", "20", "fees", "0")).andExpect(status().isCreated());
        send(post(API + "/investments"), owner, Map.of("instrumentId", current, "type", "SELL", "date", "2026-03-20",
                "units", "3", "price", "25", "fees", "0")).andExpect(status().isCreated());
        assertEquals(3, count("investment_transactions", owner.id()));
        assertAmount("3", db.sql("SELECT units FROM investment_transactions WHERE user_id = :user AND instrument_id = :legacy")
                .param("user", owner.id()).param("legacy", legacy).query(BigDecimal.class).single());
        db.sql("""
                INSERT INTO price_history (instrument_id, price_date, price)
                VALUES (:legacy, DATE '2025-03-31', 100), (:current, DATE '2026-03-31', 25)
                """).param("legacy", legacy).param("current", current).update();

        var holding = read(send(get(API + "/portfolio/holdings"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].instrument.id").value(current))
                .andExpect(jsonPath("$.items[0].costBasis").value("410.0000"))
                .andExpect(jsonPath("$.items[0].currentValue").value("1000.0000"))).get("items").get(0);
        assertAmount("40", new BigDecimal(holding.get("units").asText()));
        send(get(API + "/portfolio/holdings"), other, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].instrument.id").value(legacy))
                .andExpect(jsonPath("$.items[0].units").value("3.000000"));
        send(get(API + "/portfolio/returns?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.opening.value").value("300.0000"))
                .andExpect(jsonPath("$.closing.value").value("1000.0000"))
                .andExpect(jsonPath("$.gain").value("515.0000"));
        send(get(API + "/portfolio/tax?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.reviews").isEmpty())
                .andExpect(jsonPath("$.lots[0].cost").value("150.0000"))
                .andExpect(jsonPath("$.longTermGain").value("-75.0000"));
    }

    @Test
    void calculatesFinancialYearReturnsWithOpeningAndClosingPrices() throws Exception {
        var owner = person();
        long instrument = stock(owner, "FY" + UUID.randomUUID().toString().substring(0, 8));
        var path = API + "/portfolio/returns";
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, db.sql("SELECT COUNT(*) FROM price_history WHERE instrument_id = :id")
                .param("id", instrument).query(Integer.class).single());
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument, "type", "BUY",
                "date", "2025-03-01", "units", "10", "price", "80", "fees", "0"))
                .andExpect(status().isCreated());
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument, "type", "BUY",
                "date", "2025-04-01", "units", "5", "price", "100", "fees", "0"))
                .andExpect(status().isCreated());
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument, "type", "DIVIDEND",
                "date", "2026-03-31", "units", "1", "price", "50", "fees", "0"))
                .andExpect(status().isCreated());
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument, "type", "SELL",
                "date", "2026-04-01", "units", "15", "price", "101", "fees", "0"))
                .andExpect(status().isCreated());
        assertEquals(4, count("investment_transactions", owner.id()));
        db.sql("""
                INSERT INTO price_history (instrument_id, price_date, price)
                VALUES (:id, DATE '2025-03-28', 100), (:id, DATE '2026-04-01', 101)
                """).param("id", instrument).update();

        send(get(path).param("year", "2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.opening.value").value("1000.0000"))
                .andExpect(jsonPath("$.breakdown.realized").value("0.0000"))
                .andExpect(jsonPath("$.breakdown.investments[0].unrealized").doesNotExist())
                .andExpect(jsonPath("$.missingPrices[0].asOf").value("2026-03-31"));
        db.sql("INSERT INTO price_history (instrument_id, price_date, price) VALUES (:id, DATE '2026-03-30', 120)")
                .param("id", instrument).update();
        send(get(path).param("year", "2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.closing.value").value("1800.0000"))
                .andExpect(jsonPath("$.closing.latestPriceDate").value("2026-03-30"))
                .andExpect(jsonPath("$.gain").value("350.0000"))
                .andExpect(jsonPath("$.breakdown.investments[0].instrumentId").value(instrument))
                .andExpect(jsonPath("$.breakdown.investments[0].realized").value("0.0000"))
                .andExpect(jsonPath("$.breakdown.investments[0].unrealized").value("300.0000"))
                .andExpect(jsonPath("$.breakdown.investments[0].dividends").value("50.0000"))
                .andExpect(jsonPath("$.breakdown.investments[0].total").value("350.0000"))
                .andExpect(jsonPath("$.xirrPercent").value("23.40"))
                .andExpect(jsonPath("$.missingPrices").isEmpty());
        send(get(path).param("year", "2025"), person(), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.closing.value").value("0.0000"))
                .andExpect(jsonPath("$.breakdown.investments").isEmpty());
    }

    @Test
    void importsPrecisePricesAndMatchesStockTradesAcrossExchangesByIsin() throws Exception {
        var owner = person();
        var code = "CROSS" + UUID.randomUUID().toString().substring(0, 7).toUpperCase(java.util.Locale.ROOT);
        var isin = "INE000A01001";
        var header = "symbol,isin,trade_date,trade_type,quantity,price,exchange,trade_id\n";
        var purchase = code + "," + isin + ",2026-01-05,buy,2.000000,100.123456,NSE,P1\n";
        var sale = code + "," + isin + ",2026-01-06,sell,1.000000,110.120000,BSE,S1\n";
        var csv = header + purchase + sale;
        var suggestion = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "ZERODHA", "csv", csv)))
                .get("suggested");
        var importPath = API + "/imports";
        var input = Map.of("source", "ZERODHA", "csv", csv, "mapping", suggestion);
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, db.sql("SELECT COUNT(*) FROM instruments WHERE code = :code")
                .param("code", code).query(Integer.class).single());
        long batch = read(send(post(importPath), owner, input).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rows[0].state").value("READY"))
                .andExpect(jsonPath("$.rows[1].state").value("READY"))).get("batch").get("id").asLong();
        assertEquals(0, count("investment_transactions", owner.id()));
        send(post(importPath + "/" + batch + "/commit"), owner, null)
                .andExpect(jsonPath("$.importedRows").value(2));
        var trades = db.sql("""
                SELECT instrument_id, price, execution_exchange FROM investment_transactions
                WHERE user_id = :user AND stock_isin = :isin ORDER BY txn_date
                """).param("user", owner.id()).param("isin", isin).query((row, index) ->
                List.of(row.getLong("instrument_id"), row.getBigDecimal("price"), row.getString("execution_exchange"))).list();
        assertEquals(2, trades.size());
        assertEquals(trades.getFirst().getFirst(), trades.getLast().getFirst());
        assertEquals(new BigDecimal("100.123456"), trades.getFirst().get(1));
        assertEquals("NSE", trades.getFirst().get(2));
        assertEquals("BSE", trades.getLast().get(2));
        send(post(importPath), owner, Map.of("source", "ZERODHA", "csv", header + sale, "mapping", suggestion))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].state").value("DUPLICATE"));
    }

    @Test
    void createsGrowwStocksUsingTheSelectedFileExchange() throws Exception {
        var owner = person();
        String code = "GROW" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        assertEquals(0, count("investment_transactions", owner.id()));
        var csv = "Stock Symbol,Stock Name,Order Date,Buy/Sell,Executed Quantity,Average Price,Order ID,Status\n"
                + code + ",Example Company,06/01/2026,BUY,3,101,G001,COMPLETED\n";
        var mapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "GROWW", "csv", csv))
                .andExpect(status().isOk())).get("suggested");
        send(post(API + "/imports"), owner, Map.of("source", "GROWW", "csv", csv, "mapping", mapping))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].state").value("ERROR"));
        var batch = read(send(post(API + "/imports"), owner, Map.of("source", "GROWW", "csv", csv, "mapping", mapping, "stockExchange", "BSE"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].newInstrument.exchange").value("BSE"))
                .andExpect(jsonPath("$.rows[0].newInstrument.name").value("Example Company"))).get("batch").get("id").asLong();
        assertEquals(0, db.sql("SELECT COUNT(*) FROM instruments WHERE code = :code").param("code", code).query(Integer.class).single());
        send(post(API + "/imports/" + batch + "/commit"), owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(1));
        assertEquals(1, count("investment_transactions", owner.id()));
        assertEquals("BSE", db.sql("SELECT exchange FROM instruments WHERE code = :code").param("code", code).query(String.class).single());
    }

    @Test
    void estimatesPortfolioTaxFromBrokerSpecificLotsDividendsAndWithholding() throws Exception {
        var owner = person();
        var other = person();
        String code = "TAX" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        long instrument = stock(owner, code);
        assertEquals(0, count("investment_transactions", owner.id()));
        assertEquals(0, count("import_batches", owner.id()));
        importTrades(owner, "ZERODHA", """
                %s,2023-12-30,BUY,2,100000,Z1
                %s,2025-08-01,BUY,1,150000,Z2
                %s,2026-02-01,SELL,3,180000,Z3
                """.formatted(code, code, code), 3);
        importTrades(owner, "GROWW", """
                %s,2025-10-01,BUY,1,175000,G1
                %s,2026-01-01,SELL,1,165000,G2
                """.formatted(code, code), 2);
        send(post(API + "/investments"), owner, Map.of("instrumentId", instrument, "type", "DIVIDEND",
                "date", "2026-01-05", "units", "1", "price", "10000", "fees", "0")).andExpect(status().isCreated());
        assertEquals(6, count("investment_transactions", owner.id()));
        assertEquals(5, db.sql("SELECT COUNT(*) FROM investment_transactions WHERE user_id = :user AND import_batch_id IS NOT NULL")
                .param("user", owner.id()).query(Integer.class).single());

        String path = API + "/portfolio/tax";
        send(get(path + "?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.saleCount").value(2)).andExpect(jsonPath("$.lots.length()").value(3))
                .andExpect(jsonPath("$.lots[0].broker").value("GROWW"))
                .andExpect(jsonPath("$.lots[0].bought").value("2025-10-01"))
                .andExpect(jsonPath("$.lots[0].instrumentId").value(instrument))
                .andExpect(jsonPath("$.lots[1].broker").value("ZERODHA"))
                .andExpect(jsonPath("$.lots[1].bought").value("2023-12-30"))
                .andExpect(jsonPath("$.shortTermGain").value("20000.0000"))
                .andExpect(jsonPath("$.longTermGain").value("160000.0000"))
                .andExpect(jsonPath("$.contributions.SHORT_TERM.length()").value(1))
                .andExpect(jsonPath("$.contributions.SHORT_TERM[0].instrumentId").value(instrument))
                .andExpect(jsonPath("$.contributions.SHORT_TERM[0].gains").value("30000.0000"))
                .andExpect(jsonPath("$.contributions.SHORT_TERM[0].losses").value("-10000.0000"))
                .andExpect(jsonPath("$.contributions.SHORT_TERM[0].netGain").value("20000.0000"))
                .andExpect(jsonPath("$.contributions.LONG_TERM.length()").value(1))
                .andExpect(jsonPath("$.contributions.LONG_TERM[0].instrumentId").value(instrument))
                .andExpect(jsonPath("$.contributions.LONG_TERM[0].netGain").value("160000.0000"))
                .andExpect(jsonPath("$.grossDividends").value("10000.0000"));
        send(get(path + "?year=2024"), owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.lots").isEmpty());
        send(get(path + "?year=2025"), other, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.lots").isEmpty()).andExpect(jsonPath("$.grossDividends").value("0.0000"))
                .andExpect(jsonPath("$.contributions.SHORT_TERM").isEmpty())
                .andExpect(jsonPath("$.contributions.LONG_TERM").isEmpty());
        send(post(path + "/estimate"), owner, Map.of("year", 2025, "regime", "NEW", "otherTaxableIncome", "795000",
                "additionalDividends", "10000", "taxWithheld", "900", "confirmed", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.longTermExemption").value("125000.0000"))
                .andExpect(jsonPath("$.shortTermTax").value("4000.0000"))
                .andExpect(jsonPath("$.longTermTax").value("4375.0000"))
                .andExpect(jsonPath("$.dividendTax").value("1750.0000"))
                .andExpect(jsonPath("$.cess").value("405.0000"))
                .andExpect(jsonPath("$.taxAfterWithholding").value("9630.0000"));
    }

    @Test
    void estimatesTaxForAVerifiedDomesticEquityIndexFund() throws Exception {
        var owner = person();
        String code = "147623";
        assertEquals("EQUITY", db.sql("SELECT asset_class FROM instruments WHERE type = 'MF' AND code = :code")
                .param("code", code).query(String.class).single());
        assertEquals(0, count("investment_transactions", owner.id()));

        // AMFI may supply no category beyond Index Funds. Keep the verified catalogue classification.
        doReturn(mock(AmfiDirectory.Snapshot.class)).when(amfi).snapshot();
        String csv = """
                scheme code,trade date,trade type,quantity,nav,trade id
                147623,2024-10-07,BUY,12,40,MFB1
                147623,2025-12-15,SELL,12,45,MFS1
                """;
        var mapping = read(send(post(API + "/imports/mapping"), owner, Map.of("source", "ZERODHA", "csv", csv)))
                .get("suggested");
        var preview = read(send(post(API + "/imports"), owner,
                Map.of("source", "ZERODHA", "csv", csv, "mapping", mapping)));
        send(post(API + "/imports/" + preview.get("batch").get("id").asLong() + "/commit"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(2));
        assertEquals(2, count("investment_transactions", owner.id()));

        String path = API + "/portfolio/tax";
        send(get(path + "?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.reviews").isEmpty())
                .andExpect(jsonPath("$.lots[0].term").value("LONG_TERM"))
                .andExpect(jsonPath("$.longTermGain").value("60.0000"));
        send(post(path + "/estimate"), owner, Map.of("year", 2025, "regime", "NEW",
                "otherTaxableIncome", "800000", "confirmed", true)).andExpect(status().isOk());
    }

    @Test
    void flagsBrokerSalesWithMissingPurchaseHistoryAndWithholdsTheTaxEstimate() throws Exception {
        var owner = person();
        String code = "GAP" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        stock(owner, code);
        assertEquals(0, count("investment_transactions", owner.id()));
        importTrades(owner, "ZERODHA", code + ",2025-10-01,BUY,2,100,Z1\n", 1);
        importTrades(owner, "GROWW", code + ",2026-01-01,SELL,1,150,G1\n", 1);
        assertEquals(2, count("investment_transactions", owner.id()));
        send(get(API + "/portfolio/tax?year=2025"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.lots").isEmpty())
                .andExpect(jsonPath("$.reviews[0].broker").value("GROWW"))
                .andExpect(jsonPath("$.reviews[0].reason").value("Purchase history is incomplete for this broker and instrument."));
        send(post(API + "/portfolio/tax/estimate"), owner, Map.of("year", 2025, "regime", "NEW", "otherTaxableIncome", "0",
                "confirmed", true)).andExpect(status().isBadRequest());
    }

    @Test
    void handlesTheJuly2024RateBoundaryWithoutMixingTaxPeriods() throws Exception {
        var owner = person();
        String code = "RATE" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        stock(owner, code);
        assertEquals(0, count("investment_transactions", owner.id()));
        importTrades(owner, "ZERODHA", "%s,2024-05-01,BUY,2,1000,Z1\n%s,2024-07-22,SELL,1,2000,Z2\n".formatted(code, code), 2);
        assertEquals(2, count("investment_transactions", owner.id()));
        String path = API + "/portfolio/tax";
        var input = Map.of("year", 2024, "regime", "NEW", "otherTaxableIncome", "800000", "confirmed", true);
        send(post(path + "/estimate"), owner, input).andExpect(status().isOk())
                .andExpect(jsonPath("$.shortTermTax").value("150.0000"));
        importTrades(owner, "ZERODHA", code + ",2024-07-23,SELL,1,2000,Z3\n", 1);
        assertEquals(3, count("investment_transactions", owner.id()));
        send(get(path + "?year=2024"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.shortTermGain").value("2000.0000"))
                .andExpect(jsonPath("$.estimateUnavailable").isNotEmpty());
        send(post(path + "/estimate"), owner, input).andExpect(status().isBadRequest());
    }

    private void importTrades(Person owner, String source, String rows, int count) throws Exception {
        String csv = "Symbol,Date,Side,Units,Price,Reference\n" + rows;
        var mapping = Map.of("code", "Symbol", "date", "Date", "type", "Side", "units", "Units",
                "price", "Price", "externalId", "Reference");
        long batch = read(send(post(API + "/imports"), owner, Map.of("source", source, "csv", csv, "mapping", mapping))
                .andExpect(status().isCreated())).get("batch").get("id").asLong();
        send(post(API + "/imports/" + batch + "/commit"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(count));
    }

    @Test
    void importsStatementsAndMatchesBothSidesOfATransferWithoutInflatingSavings() throws Exception {
        var owner = person();
        var other = person();
        long sbi = account(owner, "SBI fixture", "0");
        long icici = account(owner, "ICICI fixture", "0");
        long foreign = account(other, "Other account", "0");
        var month = LocalDate.now(ZoneOffset.UTC).minusMonths(8).withDayOfMonth(5);
        var prefix = API + "/imports/statement/preview";
        var transfer = Map.of("number", 5, "date", month.toString(), "description", "Own account transfer",
                "amount", "-2500", "reference", "989898980001", "otherAccountId", icici);
        var statement = Map.of("accountId", sbi, "incomeCategoryId", category("Salary"),
                "expenseCategoryId", category("Groceries"), "rows", List.of(
                        statementRow(1, month, "Salary", "15000"),
                        statementRow(2, month, "Groceries", "-2500"),
                        statementRow(3, month, "ACH debit", "-500"),
                        statementRow(4, month, "ACH debit", "-500"),
                        transfer));
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(0, count("import_batches", owner.id()));
        assertEquals(0, count("import_previews", owner.id()));
        send(post(prefix), owner, Map.of("accountId", sbi, "rows", List.of(Map.of("number", 1,
                "date", month.toString(), "description", "Foreign", "amount", "100", "otherAccountId", foreign))))
                .andExpect(status().isNotFound());
        long batch = read(send(post(prefix), owner, statement).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rows[4].statementTransfer.transfer.toAccountId").value(icici)))
                .get("batch").get("id").longValue();
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(1, count("import_previews", owner.id()));
        send(post(API + "/imports/" + batch + "/commit"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.importedRows").value(5));
        assertEquals(6, count("transactions", owner.id()));
        assertEquals(0, count("import_previews", owner.id()));

        var incoming = Map.of("accountId", icici, "rows", List.of(Map.of("number", 1,
                "date", month.plusDays(1).toString(), "description", "Receipt on my second statement",
                "amount", "2500", "reference", "989898980001", "otherAccountId", sbi)));
        assertEquals(0, db.sql("""
                SELECT COUNT(*) FROM transactions WHERE user_id = :user AND type = 'TRANSFER_IN' AND dedupe_hash IS NOT NULL
                """).param("user", owner.id()).query(Integer.class).single());
        long otherBatch = read(send(post(prefix), owner, incoming).andExpect(status().isCreated())
                .andExpect(jsonPath("$.rows[0].message").value("Matches the other side of an existing self-transfer.")))
                .get("batch").get("id").longValue();
        send(post(API + "/imports/" + otherBatch + "/commit"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.importedRows").value(1));
        assertEquals(6, count("transactions", owner.id()));
        assertEquals(1, db.sql("""
                SELECT COUNT(*) FROM transactions WHERE user_id = :user AND type = 'TRANSFER_IN' AND dedupe_hash IS NOT NULL
                """).param("user", owner.id()).query(Integer.class).single());
        send(post(prefix), owner, statement).andExpect(status().isCreated()).andExpect(jsonPath("$.batch.duplicateRows").value(5));
        send(post(prefix), owner, incoming).andExpect(status().isCreated()).andExpect(jsonPath("$.batch.duplicateRows").value(1));
        send(get(API + "/dashboard/summary?month=" + java.time.YearMonth.from(month)), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.expenses").value("3500.0000"))
                .andExpect(jsonPath("$.trend[5].netSavings").value("11500.0000"));
        var targetDate = LocalDate.now(ZoneOffset.UTC).plusMonths(2);
        send(get(API + "/goals/savings-suggestion?date=" + targetDate + "&alreadySaved=500"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.monthsWithHistory").value(1))
                .andExpect(jsonPath("$.monthlyTarget").value("11500"))
                .andExpect(jsonPath("$.affordableTarget").value("23500.0000"));
        send(get(API + "/goals/savings-suggestion"), other, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.monthsWithHistory").value(0));
    }

    private Map<String, Object> statementRow(int number, LocalDate date, String description, String amount) {
        return Map.of("number", number, "date", date.toString(), "description", description, "amount", amount);
    }

    @Test
    void keepsTemplatesPrivateAndCanUndoAnUneditedImport() throws Exception {
        var owner = person();
        var other = person();
        long bank = account(owner, "Bank", "0");
        assertEquals(0, count("import_templates", owner.id()));
        var templates = API + "/imports/templates";
        send(post(templates), owner, Map.of("source", "EXCEL", "name", "Fixture statement", "headers", List.of("Date", "Narration", "Debit", "Credit"),
                "mapping", Map.of("date", "0", "description", "1", "debit", "2", "credit", "3", "layout", "columns")))
                .andExpect(status().isNoContent());
        send(get(templates + "?source=EXCEL"), owner, null).andExpect(jsonPath("$[0].mapping.debit").value("2"));
        send(get(templates + "?source=EXCEL"), other, null).andExpect(jsonPath("$").isEmpty());
        assertEquals(0, count("transactions", owner.id()));
        importStatement(owner, bank, List.of(statementRow(1, LocalDate.of(2026, 1, 5), "Fixture import", "-100")));
        assertEquals(1, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        long batch = read(send(get(API + "/imports/history"), owner, null).andExpect(status().isOk()))
                .get("items").get(0).get("id").asLong();
        send(post(API + "/imports/" + batch + "/undo"), other, null).andExpect(status().isNotFound());
        send(post(API + "/imports/" + batch + "/undo"), owner, null).andExpect(status().isNoContent());
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(1, count("transaction_audit", owner.id()));
        send(get(API + "/imports/history"), owner, null).andExpect(jsonPath("$.items[0].status").value("UNDONE"));
    }

    @Test
    void keepsBackgroundStatementJobsPrivateAndSurfacesReadErrors() throws Exception {
        var owner = person();
        var other = person();
        String path = API + "/imports/statement/jobs";
        var invalid = new org.springframework.mock.web.MockMultipartFile("file", "invalid.pdf", "application/pdf", "not a PDF".getBytes());
        var job = read(mvc.perform(multipart(path).file(invalid).param("format", "PDF")
                .header("Authorization", "Bearer " + owner.token())).andExpect(status().isAccepted()));
        String statusPath = path + "/" + job.get("id").asText();
        send(get(statusPath), other, null).andExpect(status().isNotFound());
        String state = "QUEUED";
        for (int count = 0; count < 40; count++) {
            state = read(send(get(statusPath), owner, null).andExpect(status().isOk())).get("status").asText();
            if ("FAILED".equals(state)) break;
            Thread.sleep(50);
        }
        assertEquals("FAILED", state);
        assertEquals(0, count("transactions", owner.id()));
        send(delete(statusPath), owner, null).andExpect(status().isNoContent());
        send(get(statusPath), owner, null).andExpect(status().isNotFound());
    }

    @Test
    void identifiesMonthlyRecurringExpensesFromTheOwnersLedger() throws Exception {
        var owner = person();
        var other = person();
        long account = account(owner, "Fixture bank", "0");
        var date = LocalDate.of(2026, 1, 5);
        assertEquals(0, count("transactions", owner.id()));
        importStatement(owner, account, List.of(
                statementRow(1, date, "Fixture toll subscription 10123456", "-100"),
                statementRow(2, date.plusMonths(1), "Fixture toll subscription 20123456", "-100"),
                statementRow(3, date.plusMonths(2), "Fixture toll subscription 30123456", "-100")));
        assertEquals(3, count("transactions", owner.id()));
        send(get(API + "/dashboard/summary?month=2026-03"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringExpenses[0].label").value("fixture toll subscription"))
                .andExpect(jsonPath("$.recurringExpenses[0].occurrences").value(3));
        send(get(API + "/dashboard/summary?month=2026-03"), other, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringExpenses").isEmpty());
    }

    @Test
    void previewsAndReclassifiesSelectedTransfersWhilePreservingExistingEntries() throws Exception {
        var owner = person();
        var other = person();
        long sending = account(owner, "Sending", "500");
        long receiving = account(owner, "Receiving", "0");
        long foreign = account(other, "Other account", "0");
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        assertEquals(0, count("statement_rules", owner.id()));
        var date = LocalDate.of(2026, 1, 5);
        String description = "Own account UPI/Receipt/Payment/999900000001/Bank";
        importStatement(owner, sending, List.of(statementRow(1, date, description, "-120"),
                statementRow(2, date.plusDays(1), "Own account UPI/Receipt/Payment/999900000002/Bank", "-80"),
                statementRow(3, date.plusDays(2), "Own account manual reference", "-30"),
                statementRow(4, date.plusDays(3), "Merchant purchase", "-20")));
        importStatement(owner, receiving, List.of(statementRow(1, date.plusDays(1), "UPI/CR/999900000001/Deposit", "120"),
                statementRow(2, date.plusDays(2), "Credit with no bank reference", "30")));
        assertEquals(6, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        var source = db.sql("""
                SELECT id FROM transactions WHERE user_id = :user AND account_id = :account AND description = :description
                    AND type = 'EXPENSE' AND transfer_group IS NULL AND category_id IS NOT NULL
                """).param("user", owner.id()).param("account", sending).param("description", description).query(Long.class).single();
        var matched = db.sql("""
                SELECT id FROM transactions WHERE user_id = :user AND account_id = :account AND amount = 120
                    AND type = 'INCOME' AND transfer_group IS NULL AND category_id IS NOT NULL
                """).param("user", owner.id()).param("account", receiving).query(Long.class).single();
        assertEquals(0, db.sql("""
                SELECT COUNT(*) FROM transactions WHERE user_id = :user AND account_id = :account AND amount = 80
                """).param("user", owner.id()).param("account", receiving).query(Integer.class).single());

        String endpoint = API + "/transactions/self-transfers";
        var request = Map.of("transactionId", source, "otherAccountId", receiving, "matchText", "Own account");
        send(post(endpoint + "/preview"), other, request).andExpect(status().isNotFound());
        send(post(endpoint + "/preview"), owner, Map.of("transactionId", source, "otherAccountId", foreign))
                .andExpect(status().isNotFound());
        var preview = read(send(post(endpoint + "/preview"), owner, request).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].action").value("LINK")).andExpect(jsonPath("$[0].counterpart.id").value(matched))
                .andExpect(jsonPath("$[1].action").value("CREATE")).andExpect(jsonPath("$[2].action").value("REVIEW")));
        assertEquals(6, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));

        var review = preview.get(2).get("alternatives").get(0);
        var link = Map.of("id", source, "counterpartId", matched, "version", preview.get(0).get("version").asText());
        var create = Map.of("id", preview.get(1).get("entry").get("id").asLong(), "version", preview.get(1).get("version").asText());
        var manual = Map.of("id", preview.get(2).get("entry").get("id").asLong(), "counterpartId", review.get("entry").get("id").asLong(),
                "version", review.get("version").asText());
        send(post(endpoint), owner, Map.of("request", request, "entries", List.of(link, Map.of("id", create.get("id"), "version", "stale"))))
                .andExpect(status().isConflict());
        assertEquals(0, count("transaction_audit", owner.id()));
        assertEquals(0, count("statement_rules", owner.id()));
        send(post(endpoint), owner, Map.of("request", request, "entries", List.of(link, create, manual), "rememberMatch", true))
                .andExpect(status().isOk()).andExpect(jsonPath("$.transfers").value(3));

        assertEquals(7, count("transactions", owner.id()));
        assertEquals(5, count("transaction_audit", owner.id()));
        assertEquals("own account", db.sql("SELECT match_text FROM statement_rules WHERE user_id = :user AND account_id = :account")
                .param("user", owner.id()).param("account", receiving).query(String.class).single());
        var outgoing = read(send(get(API + "/transactions/" + source), owner, null).andExpect(jsonPath("$.type").value("TRANSFER_OUT")));
        send(get(API + "/transactions/" + matched), owner, null).andExpect(jsonPath("$.type").value("TRANSFER_IN"))
                .andExpect(jsonPath("$.transferGroup").value(outgoing.get("transferGroup").asText()));
        send(get(API + "/accounts/" + sending), owner, null).andExpect(jsonPath("$.currentBalance").value("250.0000"));
        send(get(API + "/accounts/" + receiving), owner, null).andExpect(jsonPath("$.currentBalance").value("230.0000"));
        var summary = read(send(get(API + "/dashboard/summary?month=" + MONTH), owner, null)
                .andExpect(status().isOk()));
        assertAmount("20", new BigDecimal(summary.get("expenses").asText()));
        assertAmount("0", new BigDecimal(summary.get("income").asText()));
    }

    @Test
    void managesPrivateStatementRulesAndAddsEditableExpenseStarters() throws Exception {
        var owner = person();
        var other = person();
        long receiving = account(owner, "Receiving", "0");
        long foreign = account(other, "Foreign", "0");
        long groceries = category("Groceries");
        long shopping = category("Shopping");
        String path = API + "/imports/statement/rules";
        assertEquals(0, count("statement_rules", owner.id()));
        assertEquals(0, count("statement_rules", other.id()));
        send(post(path), owner, Map.of("matchText", "Another account", "accountId", foreign)).andExpect(status().isNotFound());
        var transfer = Map.of("matchText", "  Example   bank transfer ", "accountId", receiving);
        var created = read(send(post(path), owner, transfer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.matchText").value("example bank transfer")));
        long id = created.get("id").asLong();
        assertEquals(1, count("statement_rules", owner.id()));
        send(post(path), owner, transfer).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(id));
        send(get(path), other, null).andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        send(put(path + "/" + id), other, Map.of("matchText", "not my rule", "accountId", foreign))
                .andExpect(status().isNotFound());
        send(get(path), owner, null).andExpect(jsonPath("$[0].accountId").value(receiving));
        send(put(path + "/" + id), owner, Map.of("matchText", "flipkart", "categoryId", groceries))
                .andExpect(status().isOk()).andExpect(jsonPath("$.categoryId").value(groceries));
        assertEquals(groceries, db.sql("SELECT category_id FROM statement_rules WHERE user_id = :user AND id = :id")
                .param("user", owner.id()).param("id", id).query(Long.class).single());
        send(post(path + "/expense-starters"), owner, null).andExpect(jsonPath("$.rulesAdded").value(7));
        send(post(path + "/expense-starters"), owner, null).andExpect(jsonPath("$.rulesAdded").value(0));
        assertEquals(groceries, db.sql("SELECT category_id FROM statement_rules WHERE user_id = :user AND match_text = 'flipkart'")
                .param("user", owner.id()).query(Long.class).single());
        assertEquals(shopping, db.sql("SELECT category_id FROM statement_rules WHERE user_id = :user AND match_text = 'myntra'")
                .param("user", owner.id()).query(Long.class).single());
        send(delete(path + "/" + id), other, null).andExpect(status().isNotFound());
        send(delete(path + "/" + id), owner, null).andExpect(status().isNoContent());
        assertEquals(7, count("statement_rules", owner.id()));
    }

    @Test
    void appliesExpenseRulesToSelectedImportedExpensesWithoutChangingTheirImportIdentity() throws Exception {
        var owner = person();
        var other = person();
        long bank = account(owner, "Bank", "0");
        long savings = account(owner, "Savings", "0");
        long uncategorized = category("Other expenses");
        long shopping = category("Shopping");
        long dining = category("Dining out");
        long groceries = category("Groceries");
        String rules = API + "/imports/statement/rules";
        send(post(rules), owner, Map.of("matchText", "market app", "categoryId", shopping)).andExpect(status().isCreated());
        send(post(rules), owner, Map.of("matchText", "cafe", "categoryId", dining)).andExpect(status().isCreated());
        send(post(rules), owner, Map.of("matchText", "groceries", "categoryId", groceries)).andExpect(status().isCreated());

        assertEquals(0, count("transactions", owner.id()));
        var date = LocalDate.of(2026, 1, 5);
        importStatement(owner, bank, List.of(
                statementRow(1, date, "Market app order", "-120"),
                statementRow(2, date, "Cafe lunch", "-25"),
                statementRow(3, date, "Cafe groceries order", "-40"),
                Map.of("number", 4, "date", date.toString(), "description", "Market app custom category", "amount", "-50", "categoryId", groceries),
                Map.of("number", 5, "date", date.toString(), "description", "Market app transfer", "amount", "-100", "otherAccountId", savings),
                statementRow(6, date, "Market app refund", "10")));
        send(post(API + "/transactions"), owner, Map.of("accountId", bank, "categoryId", uncategorized, "amount", "9",
                "type", "EXPENSE", "date", date.toString(), "description", "Market app manual entry")).andExpect(status().isCreated());
        assertEquals(8, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        long expense = db.sql("""
                SELECT id FROM transactions WHERE user_id = :user AND description = 'Market app order'
                    AND type = 'EXPENSE' AND category_id = :category AND import_batch_id IS NOT NULL
                """).param("user", owner.id()).param("category", uncategorized).query(Long.class).single();
        String fingerprint = "SELECT dedupe_hash FROM transactions WHERE user_id = :user AND id = :id";
        String originalHash = db.sql(fingerprint).param("user", owner.id()).param("id", expense).query(String.class).single();
        assertNotNull(originalHash);

        String path = rules + "/past-expenses";
        var preview = read(send(get(path), owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(3)));
        send(get(path + "?includeCategorized=true"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(4));
        send(get(path), other, null).andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty());
        var row = java.util.stream.StreamSupport.stream(preview.get("rows").spliterator(), false)
                .filter(item -> item.get("expense").get("id").asLong() == expense).findFirst().orElseThrow();
        var selection = Map.of("id", expense, "version", row.get("version").asText());
        send(post(path), other, Map.of("selections", List.of(selection))).andExpect(status().isConflict());
        send(post(path), owner, Map.of("selections", List.of(selection, Map.of("id", expense + 1, "version", "stale"))))
                .andExpect(status().isConflict());
        assertEquals(0, count("transaction_audit", owner.id()));
        send(post(path), owner, Map.of("selections", List.of(selection)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.updated").value(1));

        assertEquals(8, count("transactions", owner.id()));
        assertEquals(1, count("transaction_audit", owner.id()));
        assertEquals(originalHash, db.sql(fingerprint).param("user", owner.id()).param("id", expense).query(String.class).single());
        send(get(API + "/transactions/" + expense), owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.categoryId").value(shopping));
        send(get(path), owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2));
        send(post(path), owner, Map.of("selections", List.of(selection))).andExpect(status().isConflict());
        assertEquals(1, count("transaction_audit", owner.id()));
    }

    @Test
    void appliesIncomeRulesOnlyToMatchingImportedCreditsInTheScopedAccount() throws Exception {
        var owner = person();
        var other = person();
        long bank = account(owner, "Payroll bank", "0");
        long second = account(owner, "Other bank", "0");
        long salary = category("Salary");
        long otherIncome = category("Other income");
        var date = LocalDate.of(2026, 1, 5);
        String rules = API + "/imports/statement/rules";
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(0, count("statement_rules", owner.id()));
        var rule = Map.of("matchText", "ACME PAYROLL", "categoryId", salary, "sourceAccountId", bank);
        send(post(rules), owner, rule).andExpect(status().isCreated()).andExpect(jsonPath("$.matchText").value("acme payroll"));
        send(post(rules), other, rule).andExpect(status().isNotFound());
        importStatement(owner, bank, List.of(statementRow(1, date, "NEFT ACME\nPAYROLL", "1000"),
                statementRow(2, date, "ACME PAYROLL adjustment", "-50"),
                statementRow(3, date, "Unrelated credit", "20")));
        importStatement(owner, second, List.of(statementRow(1, date, "NEFT ACME PAYROLL", "500")));
        assertEquals(4, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        var original = db.sql("SELECT id, category_id FROM transactions WHERE user_id = :user AND account_id = :bank AND amount = 1000")
                .param("user", owner.id()).param("bank", bank).query().singleRow();
        long id = ((Number) original.get("id")).longValue();
        assertEquals(otherIncome, ((Number) original.get("category_id")).longValue());

        String path = rules + "/past-income";
        send(get(rules + "/past-expenses"), owner, null).andExpect(jsonPath("$.rows").isEmpty());
        send(get(path), other, null).andExpect(jsonPath("$.rows").isEmpty());
        var matches = read(send(get(path), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].expense.id").value(id))
                .andExpect(jsonPath("$.rows[0].expense.suggestedCategoryId").value(salary)));
        var selection = Map.of("selections", List.of(Map.of("id", id, "version", matches.get("rows").get(0).get("version").asText())));
        send(post(path), owner, selection).andExpect(status().isOk()).andExpect(jsonPath("$.updated").value(1));
        send(post(path), owner, selection).andExpect(status().isConflict());
        assertEquals(1, count("transaction_audit", owner.id()));
        send(get(API + "/transactions/" + id), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(salary)).andExpect(jsonPath("$.type").value("INCOME"));
        send(get(API + "/dashboard/summary?month=2026-01"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.incomeByCategory[0].category").value("Salary"))
                .andExpect(jsonPath("$.incomeByCategory[0].amount").value("1000.0000"))
                .andExpect(jsonPath("$.incomeByCategory[1].amount").value("520.0000"));
    }

    @Test
    void showsIncomeAndSavingsByCategoryForTheSelectedMonth() throws Exception {
        var owner = person();
        var other = person();
        long bank = account(owner, "Bank", "0");
        long savings = account(owner, "Savings account", "0");
        long salary = category("Salary");
        long interest = category("Interest");
        long brokerage = category("Brokerage");
        long ppf = category("PPF");
        var date = LocalDate.of(2026, 1, 5);
        assertEquals(0, count("transactions", owner.id()));
        importStatement(owner, bank, List.of(
                Map.of("number", 1, "date", date, "description", "Payroll", "amount", "1000", "categoryId", salary),
                Map.of("number", 2, "date", date, "description", "Deposit interest", "amount", "25", "categoryId", interest),
                Map.of("number", 3, "date", date, "description", "Bank interest", "amount", "15", "categoryId", interest),
                Map.of("number", 4, "date", date, "description", "Broker deposit", "amount", "-200", "categoryId", brokerage, "type", "SAVINGS"),
                Map.of("number", 5, "date", date, "description", "PPF deposit", "amount", "-100", "categoryId", ppf, "type", "SAVINGS"),
                Map.of("number", 6, "date", date.plusMonths(1), "description", "Next payroll", "amount", "950", "categoryId", salary)));
        send(post(API + "/transactions/transfers"), owner, Map.of("fromAccountId", bank, "toAccountId", savings,
                "amount", "60", "date", date, "description", "Own account transfer")).andExpect(status().isCreated());
        assertEquals(8, count("transactions", owner.id()));

        String path = API + "/dashboard/summary?month=2026-01";
        send(get(path), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.incomeByCategory.length()").value(2))
                .andExpect(jsonPath("$.incomeByCategory[0].category").value("Salary"))
                .andExpect(jsonPath("$.incomeByCategory[0].amount").value("1000.0000"))
                .andExpect(jsonPath("$.incomeByCategory[1].category").value("Interest"))
                .andExpect(jsonPath("$.incomeByCategory[1].amount").value("40.0000"))
                .andExpect(jsonPath("$.savingsByCategory.length()").value(2))
                .andExpect(jsonPath("$.savingsByCategory[0].category").value("Brokerage"))
                .andExpect(jsonPath("$.savingsByCategory[0].amount").value("200.0000"))
                .andExpect(jsonPath("$.savingsByCategory[1].category").value("PPF"))
                .andExpect(jsonPath("$.savingsByCategory[1].amount").value("100.0000"))
                .andExpect(jsonPath("$.spendByCategory").isEmpty());
        send(get(path), other, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.incomeByCategory").isEmpty())
                .andExpect(jsonPath("$.savingsByCategory").isEmpty());
    }

    @Test
    void recordsSavingsContributionsWithoutAddingThemToSpendingOrPortfolioValue() throws Exception {
        var owner = person();
        long bank = account(owner, "Bank", "2000");
        long brokerage = category("Brokerage");
        long ppf = category("PPF");
        long expense = category("Other expenses");
        var date = LocalDate.now(ZoneOffset.UTC).minusMonths(1).withDayOfMonth(5);
        var brokerDebit = Map.<String, Object>of("number", 3, "date", date.toString(), "description", "Zerodha funds fixture",
                "amount", "-300", "reference", "999900002381");
        var ppfDebit = Map.<String, Object>of("number", 4, "date", date.toString(), "description", "PPF deposit fixture",
                "amount", "-200", "reference", "999900002382", "type", "SAVINGS", "categoryId", ppf);
        assertEquals(0, count("transactions", owner.id()));
        assertEquals(0, count("statement_rules", owner.id()));
        importStatement(owner, bank, List.of(statementRow(1, date, "Pay", "1000"),
                statementRow(2, date, "Spending", "-100"), brokerDebit, ppfDebit));
        assertEquals(4, count("transactions", owner.id()));
        assertEquals(0, count("transaction_audit", owner.id()));
        assertEquals(expense, db.sql("""
                SELECT category_id FROM transactions WHERE user_id = :user AND description = 'Zerodha funds fixture' AND type = 'EXPENSE'
                """).param("user", owner.id()).query(Long.class).single());
        assertEquals(ppf, db.sql("""
                SELECT category_id FROM transactions WHERE user_id = :user AND description = 'PPF deposit fixture' AND type = 'SAVINGS'
                """).param("user", owner.id()).query(Long.class).single());

        String rules = API + "/imports/statement/rules";
        send(post(rules), owner, Map.of("matchText", "zerodha funds", "categoryId", brokerage)).andExpect(status().isCreated());
        var match = read(send(get(rules + "/past-expenses"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1)).andExpect(jsonPath("$.rows[0].expense.suggestedType").value("SAVINGS")))
                .get("rows").get(0);
        send(post(rules + "/past-expenses"), owner, Map.of("selections", List.of(Map.of(
                "id", match.get("expense").get("id").asLong(), "version", match.get("version").asText()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.updated").value(1));
        assertEquals(4, count("transactions", owner.id()));
        send(get(API + "/transactions?type=SAVINGS"), owner, null).andExpect(jsonPath("$.total").value(2));
        var summary = read(send(get(API + "/dashboard/summary?month=" + java.time.YearMonth.from(date)), owner, null)
                .andExpect(status().isOk()));
        assertAmount("100", new BigDecimal(summary.get("expenses").asText()));
        assertAmount("500", new BigDecimal(summary.get("savingsContributions").asText()));
        assertAmount("2400", new BigDecimal(summary.get("accountBalance").asText()));
        assertAmount("0", new BigDecimal(summary.get("portfolio").get("currentValue").asText()));
        assertAmount("900", new BigDecimal(summary.get("trend").get(5).get("netSavings").asText()));
        send(get(API + "/goals/savings-suggestion"), owner, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.monthlyTarget").value("400"));

        var brokerSaving = new java.util.HashMap<>(brokerDebit);
        brokerSaving.put("type", "SAVINGS");
        brokerSaving.put("categoryId", brokerage);
        send(post(API + "/imports/statement/preview"), owner, Map.of("accountId", bank, "rows", List.of(brokerSaving, ppfDebit)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.batch.duplicateRows").value(2));
        var invalidCredit = new java.util.HashMap<>(ppfDebit);
        invalidCredit.put("amount", "200");
        send(post(API + "/imports/statement/preview"), owner, Map.of("accountId", bank, "rows", List.of(invalidCredit)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.rows[0].state").value("ERROR"));
    }

    private void importStatement(Person owner, long account, List<Map<String, Object>> rows) throws Exception {
        var preview = read(send(post(API + "/imports/statement/preview"), owner, Map.of("accountId", account,
                "incomeCategoryId", category("Other income"), "expenseCategoryId", category("Other expenses"), "rows", rows))
                .andExpect(status().isCreated()));
        send(post(API + "/imports/" + preview.get("batch").get("id").asLong() + "/commit"), owner, null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.importedRows").value(rows.size()));
    }

    private Person person() throws Exception {
        String email = email();
        send(post(API + "/auth/register"), null, Map.of("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        long id = db.sql("SELECT id FROM users WHERE email = :email").param("email", email).query(Long.class).single();
        return new Person(id, email, login(email));
    }

    private String email() {
        return UUID.randomUUID() + "@example.test";
    }

    private String login(String email) throws Exception {
        return read(send(post(API + "/auth/login"), null, Map.of("email", email, "password", PASSWORD))
                .andExpect(status().isOk())).get("token").asText();
    }

    private long stock(Person owner, String code) throws Exception {
        return read(send(post(API + "/instruments"), owner,
                Map.of("type", "STOCK", "code", code, "name", "Example Equity", "exchange", "NSE", "assetClass", "EQUITY"))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    private long account(Person owner, String name, String balance) throws Exception {
        return read(send(post(API + "/accounts"), owner, Map.of("name", name, "type", "BANK", "openingBalance", balance))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    private long category(String name) {
        return db.sql("SELECT id FROM categories WHERE user_id IS NULL AND name = :name")
                .param("name", name).query(Long.class).single();
    }

    private Map<String, Object> cashRow(long account, long category, String amount) {
        return Map.of("accountId", account, "categoryId", category, "amount", amount,
                "type", "EXPENSE", "date", "2026-01-05", "description", "Groceries");
    }

    private int count(String table, long user) {
        return db.sql("SELECT COUNT(*) FROM " + table + " WHERE user_id = :user")
                .param("user", user).query(Integer.class).single();
    }

    private ResultActions send(AbstractMockHttpServletRequestBuilder<?> builder, Person user, Object body) throws Exception {
        if (user != null) {
            builder.header("Authorization", "Bearer " + user.token());
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(builder);
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private void assertAmount(String expected, BigDecimal value) {
        assertEquals(0, new BigDecimal(expected).compareTo(value));
    }
}
