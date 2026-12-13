package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Состояние загрузки модели из {@code GET /api/ps} Ollama. Ошибка запроса не
 * считается «модель грузится»: такт не должен врать, когда Ollama недоступна.
 */
public final class OllamaPhaseProbe implements ModelPhaseProbe {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .build();

    public OllamaPhaseProbe(String ollamaUrl) {
        this.baseUrl = ollamaUrl == null || ollamaUrl.isBlank()
                ? "http://127.0.0.1:11434"
                : ollamaUrl.replaceAll("/+$", "");
    }

    @Override
    public boolean loaded(String model) {
        if (model == null || model.isBlank()) {
            return true;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/ps"))
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return true;
            }
            JsonNode items = JSON.readTree(response.body()).path("models");
            for (JsonNode item : items) {
                String name = item.path("name").asText("");
                if (name.isBlank()) {
                    name = item.path("model").asText("");
                }
                if (model.equals(name)) {
                    return true;
                }
            }
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception e) {
            // Неизвестное состояние: фазу загрузки не показываем.
            return true;
        }
    }
}
