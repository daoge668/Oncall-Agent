package org.example.agent.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class QueryMetricsTools {
    private static final Logger logger = LoggerFactory.getLogger(QueryMetricsTools.class);

    public static final String TOOL_QUERY_PROMETHEUS_ALERTS = "queryPrometheusAlerts";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${prometheus.base-url}")
    private String prometheusBaseUrl;

    @Value("${prometheus.timeout:10}")
    private int timeout;

    private OkHttpClient httpClient;

    @jakarta.annotation.PostConstruct
    public void init() {
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(timeout))
                .readTimeout(Duration.ofSeconds(timeout))
                .build();
        logger.info("QueryMetricsTools initialized. Prometheus URL: {}", prometheusBaseUrl);
    }

    @Tool(description = "Query active alerts from Prometheus. Returns all current Prometheus alerts with labels, annotations, state, active time, duration, and value.")
    public String queryPrometheusAlerts() {
        try {
            PrometheusAlertsResult result = fetchPrometheusAlerts();
            if (!"success".equals(result.getStatus())) {
                return buildErrorResponse("Prometheus API returned non-success status: " + result.getStatus(), result.getError());
            }

            List<SimplifiedAlert> alerts = simplifyAlerts(result);
            PrometheusAlertsOutput output = new PrometheusAlertsOutput();
            output.setSuccess(true);
            output.setAlerts(alerts);
            output.setMessage(String.format("Successfully found %d active alerts", alerts.size()));
            logger.info("Prometheus alert query completed: {} alerts", alerts.size());
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(output);
        } catch (Exception e) {
            logger.error("Failed to query Prometheus alerts", e);
            return buildErrorResponse("Query failed", e.getMessage());
        }
    }

    private PrometheusAlertsResult fetchPrometheusAlerts() throws Exception {
        String apiUrl = prometheusBaseUrl.replaceAll("/+$", "") + "/api/v1/alerts";
        Request request = new Request.Builder()
                .url(apiUrl)
                .get()
                .build();

        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new RuntimeException("HTTP request failed: " + response.code());
            }
            if (response.body() == null) {
                throw new RuntimeException("Prometheus returned an empty response body");
            }
            return objectMapper.readValue(response.body().string(), PrometheusAlertsResult.class);
        }
    }

    private List<SimplifiedAlert> simplifyAlerts(PrometheusAlertsResult result) {
        if (result.getData() == null || result.getData().getAlerts() == null) {
            return List.of();
        }

        List<SimplifiedAlert> alerts = new ArrayList<>();
        for (PrometheusAlert alert : result.getData().getAlerts()) {
            Map<String, String> labels = alert.getLabels() == null ? Map.of() : alert.getLabels();
            Map<String, String> annotations = alert.getAnnotations() == null ? Map.of() : alert.getAnnotations();

            SimplifiedAlert simplified = new SimplifiedAlert();
            simplified.setAlertName(labels.getOrDefault("alertname", "unknown"));
            simplified.setDescription(firstNonBlank(
                    annotations.get("description"),
                    annotations.get("summary"),
                    labels.toString()));
            simplified.setState(alert.getState());
            simplified.setActiveAt(alert.getActiveAt());
            simplified.setDuration(calculateDuration(alert.getActiveAt()));
            simplified.setValue(alert.getValue());
            simplified.setLabels(labels);
            simplified.setAnnotations(annotations);
            alerts.add(simplified);
        }
        return alerts;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private String calculateDuration(String activeAtStr) {
        try {
            if (activeAtStr == null || activeAtStr.isBlank()) {
                return "unknown";
            }
            Duration duration = Duration.between(Instant.parse(activeAtStr), Instant.now());
            long hours = duration.toHours();
            long minutes = duration.toMinutes() % 60;
            long seconds = duration.getSeconds() % 60;
            if (hours > 0) {
                return String.format("%dh%dm%ds", hours, minutes, seconds);
            }
            if (minutes > 0) {
                return String.format("%dm%ds", minutes, seconds);
            }
            return String.format("%ds", seconds);
        } catch (Exception e) {
            logger.warn("Failed to parse alert activeAt: {}", activeAtStr, e);
            return "unknown";
        }
    }

    private String buildErrorResponse(String message, String error) {
        try {
            PrometheusAlertsOutput output = new PrometheusAlertsOutput();
            output.setSuccess(false);
            output.setMessage(message);
            output.setError(error);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(output);
        } catch (Exception e) {
            return String.format("{\"success\":false,\"message\":\"%s\",\"error\":\"%s\"}", message, error);
        }
    }

    @Data
    public static class PrometheusAlert {
        private Map<String, String> labels;
        private Map<String, String> annotations;
        private String state;
        private String activeAt;
        private String value;
    }

    @Data
    public static class PrometheusAlertsResult {
        private String status;
        private AlertsData data;
        private String error;
        private String errorType;
    }

    @Data
    public static class AlertsData {
        private List<PrometheusAlert> alerts = new ArrayList<>();
    }

    @Data
    public static class SimplifiedAlert {
        @JsonProperty("alert_name")
        private String alertName;

        @JsonProperty("description")
        private String description;

        @JsonProperty("state")
        private String state;

        @JsonProperty("active_at")
        private String activeAt;

        @JsonProperty("duration")
        private String duration;

        @JsonProperty("value")
        private String value;

        @JsonProperty("labels")
        private Map<String, String> labels;

        @JsonProperty("annotations")
        private Map<String, String> annotations;
    }

    @Data
    public static class PrometheusAlertsOutput {
        @JsonProperty("success")
        private boolean success;

        @JsonProperty("alerts")
        private List<SimplifiedAlert> alerts;

        @JsonProperty("message")
        private String message;

        @JsonProperty("error")
        private String error;
    }
}
