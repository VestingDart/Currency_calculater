package io.github.vestingdart.currencycalculator.market;

/**
 * No provider could deliver the requested price or history right now (all sources failed or none
 * supports the asset). The web API answers this with HTTP 503.
 */
public class DataUnavailableException extends RuntimeException {

    public DataUnavailableException(String message) {
        super(message);
    }
}
