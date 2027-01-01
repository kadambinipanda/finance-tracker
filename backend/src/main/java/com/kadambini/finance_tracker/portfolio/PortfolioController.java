package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.portfolio.PortfolioService.Target;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
class PortfolioController {
    private final PortfolioService portfolio;
    private final InstrumentService instruments;
    private final ManualStockPrices prices;
    private final StockPriceRefresh stockPriceRefresh;
    private final AmfiJob navRefresh;
    private final FiscalPortfolioReturns fiscalReturns;
    private final PortfolioTaxService tax;

    PortfolioController(PortfolioService portfolio, InstrumentService instruments, ManualStockPrices prices,
                        StockPriceRefresh stockPriceRefresh, AmfiJob navRefresh, PortfolioTaxService tax,
                        FiscalPortfolioReturns fiscalReturns) {
        this.portfolio = portfolio;
        this.instruments = instruments;
        this.prices = prices;
        this.stockPriceRefresh = stockPriceRefresh;
        this.navRefresh = navRefresh;
        this.tax = tax;
        this.fiscalReturns = fiscalReturns;
    }

    record TargetInput(@NotNull List<@NotNull @Valid Target> targets) {}
    record PriceRefresh(int holdings, int pricesReceived, int fundHoldings, int navsReceived, String stockWarning) {}

    @GetMapping("/instruments")
    Api.Page<InstrumentService.Instrument> instruments(@RequestParam(required = false) String search,
            @RequestParam(required = false) InstrumentService.Type type, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return instruments.search(search, type, page, size);
    }

    @PostMapping("/instruments")
    @ResponseStatus(HttpStatus.CREATED)
    InstrumentService.Instrument instrument(@Valid @RequestBody InstrumentService.Input input) {
        return instruments.create(input);
    }

    @PostMapping("/investments")
    @ResponseStatus(HttpStatus.CREATED)
    PortfolioService.Investment invest(Principal principal, @Valid @RequestBody PortfolioService.Input input) {
        return portfolio.add(Api.user(principal), input);
    }

    @GetMapping("/portfolio/holdings")
    Api.Page<PortfolioService.Holding> holdings(Principal principal, @RequestParam(defaultValue = "0") int page,
                                                                @RequestParam(defaultValue = "25") int size) {
        return portfolio.holdings(Api.user(principal), page, size);
    }

    @GetMapping("/portfolio/summary")
    PortfolioService.Summary summary(Principal principal) {
        return portfolio.summary(Api.user(principal), true);
    }

    @GetMapping("/portfolio/returns")
    FiscalPortfolioReturns.Report fiscalReturns(Principal principal, @RequestParam int year) {
        return fiscalReturns.report(Api.user(principal), year);
    }

    @PostMapping("/portfolio/returns/prices")
    FiscalPortfolioReturns.Refresh refreshFiscalPrices(Principal principal, @RequestParam int year) {
        return fiscalReturns.refresh(Api.user(principal), year);
    }

    @GetMapping("/portfolio/tax")
    PortfolioTaxService.Report taxReport(Principal principal, @RequestParam int year) {
        return tax.report(Api.user(principal), year);
    }

    @PostMapping("/portfolio/tax/estimate")
    PortfolioTaxService.Estimate taxEstimate(Principal principal, @Valid @RequestBody PortfolioTaxService.EstimateInput input) {
        return tax.estimate(Api.user(principal), input);
    }

    @GetMapping("/portfolio/allocation")
    List<RebalancePlan.Weight> allocation(Principal principal) {
        return portfolio.allocation(Api.user(principal));
    }

    @GetMapping("/portfolio/rebalance")
    List<RebalancePlan.Suggestion> rebalance(Principal principal, @RequestParam(required = false) BigDecimal newMoney) {
        return portfolio.rebalance(Api.user(principal), newMoney);
    }

    @GetMapping("/portfolio/targets")
    List<RebalancePlan.Target> targets(Principal principal) {
        return portfolio.targets(Api.user(principal));
    }

    @PutMapping("/portfolio/targets")
    List<RebalancePlan.Target> targets(Principal principal, @Valid @RequestBody TargetInput input) {
        return portfolio.setTargets(Api.user(principal), input.targets());
    }

    @PostMapping("/prices")
    @ResponseStatus(HttpStatus.CREATED)
    PriceProvider.Quote price(Principal principal, @Valid @RequestBody ManualStockPrices.Input input) {
        return prices.put(Api.user(principal), input);
    }

    @PostMapping("/portfolio/prices/refresh")
    PriceRefresh refreshPrices(Principal principal) {
        long user = Api.user(principal);
        var funds = navRefresh.refresh(user);
        try {
            var stocks = stockPriceRefresh.refresh(user);
            return new PriceRefresh(stocks.holdings(), stocks.pricesReceived(), funds.holdings(), funds.navsReceived(), null);
        } catch (ResponseStatusException exception) {
            if (funds.holdings() == 0) throw exception;
            return new PriceRefresh(0, 0, funds.holdings(), funds.navsReceived(), exception.getReason());
        }
    }
}
