package ru.pyshkov.huginn.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.hybrid.CloudGateway;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Статус облака для браузера.
 *
 * <p>Браузер видит только серверный прокси: модель, провайдера, источник ключа
 * ({@code config|env|keychain|none}) и признак того, что ключ не попал в
 * клиентские ресурсы. Значение ключа и его части не отдаются. Payload
 * дополнительно проверяется {@link CloudKeyGuard} на вхождение ключа.</p>
 */
@RestController
@RequestMapping("/api/cloud")
public class CloudController {

    private final CloudGateway cloud;
    private final CloudKeyGuard guard;

    public CloudController(CloudGateway cloud, CloudKeyGuard guard) {
        if (cloud == null) {
            throw new IllegalArgumentException("Облачный шлюз обязателен");
        }
        if (guard == null) {
            throw new IllegalArgumentException("Проверка ключа в клиенте обязательна");
        }
        this.cloud = cloud;
        this.guard = guard;
    }

    /** Доступность облака, модель, источник ключа и проверка статики. */
    @GetMapping("/status")
    public Map<String, Object> status() {
        CloudGateway.Probe probe = cloud.probe();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("available", probe.available());
        payload.put("latencyMs", probe.latencyMs());
        payload.put("model", cloud.model());
        payload.put("provider", "deepseek");
        payload.put("keySource", cloud.keySource());
        payload.put("proxy", "server");
        payload.put("checkedAt", probe.checkedAt().toString());
        CloudKeyGuard.Check check;
        try {
            check = guard.check(payload);
        } catch (RuntimeException e) {
            check = new CloudKeyGuard.Check(false, List.of(), List.of());
        }
        payload.put("keyInClient", check.keyInClient());
        payload.put("checkedAssets", check.checkedAssets());
        return payload;
    }
}
