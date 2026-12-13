package io.github.vestingdart.currencycalculator.market;

import io.github.vestingdart.currencycalculator.model.Quote;

import java.util.Map;

/** Gets notified when prices change - used by the live stream of the dashboard. */
public interface MarketListener {

    /** Called with all quotes whose price changed in the last refresh (keyed by asset code). */
    void quotesUpdated(Map<String, Quote> changed);

    /** Called after every background refresh round (also when nothing changed). */
    default void refreshFinished() {
    }
}
