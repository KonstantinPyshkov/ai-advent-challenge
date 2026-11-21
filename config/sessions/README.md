# Локальные инварианты чатов

При создании чата приложение создаёт здесь файл:

```text
<session-id>.json
```

Шаблон нового чата — `_default.json`. Сейчас в нём 8 базовых инвариантов
Дня 14; в глобальном `config/invariants.json` — общее правило идентичности.

Формат совпадает с `config/invariants.json`:

Пример локального правила:

```json
{
  "id": "local.pilot-budget",
  "source": "user",
  "title": "Бюджет этого пилота",
  "category": "business",
  "rule": "Бюджет не более 150 000 ₽.",
  "enforcement": "MAX_AMOUNT",
  "maxAmount": 150000,
  "contextTerms": ["бюджет"],
  "active": true
}
```

Файлы `*.json` в этой папке не коммитятся: это состояние конкретного чата.
В репозитории остаются только этот README и шаблон `_default.json`
(см. `.gitignore`).

Пустой файл или `invariants: []` означает, что локальных инвариантов нет.
