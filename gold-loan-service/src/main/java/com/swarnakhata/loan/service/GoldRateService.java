package com.swarnakhata.loan.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Today's gold price per gram in rupees. Taken from GOLD_RATE_PER_GRAM_24K when that is set, otherwise
 * fetched online (xaus.com, free, no key) and remembered for an hour.
 * The online figure is the 24K spot price; it does not include Indian import duty or GST, so
 * ALERT_GOLD_RATE_ADJUST_PERCENT can be used to add them.
 */
@Service
public class GoldRateService {

    private static final Logger log = LoggerFactory.getLogger(GoldRateService.class);
    private static final Duration CACHE_FOR = Duration.ofHours(1);
    private static final Pattern KARAT = Pattern.compile("(?i)\\b(\\d{1,2})\\s*(?:k|kt|karat|carat)\\b");

    private final String manualRate;
    private final String url;
    private final BigDecimal adjustPercent;
    private final boolean useKarat;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private volatile BigDecimal cachedRate;
    private volatile Instant cachedAt;

    public GoldRateService(@Value("${app.alerts.manual-rate-per-gram-24k:}") String manualRate,
                           @Value("${app.alerts.rate-url}") String url,
                           @Value("${app.alerts.rate-adjust-percent:0}") String adjustPercent,
                           @Value("${app.alerts.use-karat:true}") boolean useKarat) {
        this.manualRate = manualRate == null ? "" : manualRate.trim();
        this.url = url;
        this.adjustPercent = parse(adjustPercent, BigDecimal.ZERO);
        this.useKarat = useKarat;
    }

    public String sourceDescription() {
        return manualRate.isEmpty() ? "xaus.com live 24K spot price (INR per gram)" : "fixed rate from GOLD_RATE_PER_GRAM_24K";
    }

    /** 24K rate per gram after the adjustment, or empty when no rate can be had right now. */
    public Optional<BigDecimal> rate24kPerGram() {
        BigDecimal base = manualRate.isEmpty() ? onlineRate() : parse(manualRate, null);
        if (base == null || base.signum() <= 0) return Optional.empty();
        BigDecimal factor = BigDecimal.ONE.add(adjustPercent.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
        return Optional.of(base.multiply(factor).setScale(2, RoundingMode.HALF_UP));
    }

    /** 22K item: 22/24 of the 24K rate. No karat in the description (or the option is off) = treated as 24K. */
    public BigDecimal karatFactor(String description) {
        if (!useKarat || description == null) return BigDecimal.ONE;
        Matcher m = KARAT.matcher(description);
        if (m.find()) {
            int k = Integer.parseInt(m.group(1));
            if (k >= 8 && k <= 24) return BigDecimal.valueOf(k).divide(BigDecimal.valueOf(24), 6, RoundingMode.HALF_UP);
        }
        return BigDecimal.ONE;
    }

    private BigDecimal onlineRate() {
        Instant at = cachedAt;
        if (cachedRate != null && at != null && at.plus(CACHE_FOR).isAfter(Instant.now())) return cachedRate;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json").GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Gold rate service answered HTTP {}", response.statusCode());
                return null;
            }
            JsonNode root = mapper.readTree(response.body());
            String state = root.findPath("data_state").path("status").asText("").toLowerCase();
            if (state.contains("stale") || state.contains("error") || state.contains("unavailable")) {
                log.warn("Gold rate data is not live (status: {}), skipping", state);
                return null;
            }
            JsonNode price = root.findPath("xau").path("price");
            if (!price.isNumber() || price.decimalValue().signum() <= 0) {
                log.warn("Gold rate response had no usable xau.price");
                return null;
            }
            cachedRate = price.decimalValue();
            cachedAt = Instant.now();
            log.info("Gold rate fetched: {} INR per gram (24K spot)", cachedRate);
            return cachedRate;
        } catch (Exception e) {
            log.warn("Could not fetch the gold rate: {}", e.toString());
            return null;
        }
    }

    private static BigDecimal parse(String s, BigDecimal fallback) {
        try {
            return new BigDecimal(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
