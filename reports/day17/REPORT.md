# День 17. Свой MCP-сервер

## Вывод

Агент подключил собственный MCP-сервер, вызвал `weather_forecast` и использовал результат: прогноз для «Саранск», минимум на 2026-11-30 — -7 °C. Значение взято из результата инструмента, схема параметров ушла модели в запросе.

## Проверки

| Проверка | Результат | Значение |
|---|---|---|
| Профиль дня | ✅ | concise/no_code |
| Сервер weather | ✅ | connected |
| Только свой сервер | ✅ | 1 сервер |
| Протокол | ✅ | 2025-11-25 |
| Инструментов от сервера | ✅ | 1 |
| Инструмент в панели | ✅ | weather_forecast weather |
| Описание инструмента | ✅ | Прогноз погоды по городу на 1–7 дней: даты, минимальная и максимальная температу |
| Источник вызова | ✅ | weather |
| Дней в результате | ✅ | 3 |
| Город в результате | ✅ | Саранск |
| Поля результата | ✅ | country, timezone, unit, source, retrieved_at |
| Единицы результата | ✅ | °C |
| Дата сегодня | ✅ | 2026-11-29 vs 2026-11-29 |
| Дата завтра | ✅ | 2026-11-30 vs 2026-11-30 |
| Целая температура | ✅ | -7 |
| tmin в ответе модели | ✅ | ждём -7: Завтра, 30 ноября, минимальная температура в Саранске ожидается −7 °C. Так как она ниже нуля, ответ: нужна тёплая куртка |
| Вывод по температуре | ✅ | нужна |
| Карточка вызова | ✅ | ok |
| Инструментов в запросе | ✅ | 4: current_time, calculator, city_time, weather_forecast |
| Обязательный city | ✅ | ['city'] |
| Тип и описание city | ✅ | type=string, minLength=1 |
| days: 1–7 и default 3 | ✅ | min=1, max=7, default=3 |
| units: enum и default | ✅ | enum=['celsius', 'fahrenheit'], default=celsius |
| additionalProperties | ✅ | False |
| Полное тело в raw | ✅ | 4 инструментов, 5 сообщений |
| Модалка тела запроса | ✅ | схема в теле |
| Тело напечатано в лог | ✅ | INFO-строка с числом сообщений |

## Инструмент и схема

```json
{
  "type": "object",
  "properties": {
    "city": {
      "type": "string",
      "description": "Город на русском или английском, например: Саранск",
      "minLength": 1
    },
    "days": {
      "type": "integer",
      "description": "Сколько дней прогноза: от 1 до 7",
      "minimum": 1,
      "maximum": 7,
      "default": 3
    },
    "units": {
      "type": "string",
      "description": "Единицы температуры",
      "enum": [
        "celsius",
        "fahrenheit"
      ],
      "default": "celsius"
    }
  },
  "required": [
    "city"
  ],
  "additionalProperties": false
}
```

## Тело запроса

В запросе 4 инструмента: `current_time`, `calculator`, `city_time`, `weather_forecast`.

Полный JSON: `automation/raw/day17-request.json` (5 сообщений).

Фрагмент запроса (служебные поля и `tools`):

```json
{
  "purpose": "chat",
  "model": "deepseek-flash",
  "toolCount": 4,
  "tools": [
    {
      "name": "current_time",
      "description": "Возвращает текущие локальные дату и время",
      "parameters": {
        "type": "object",
        "properties": {},
        "required": []
      }
    },
    {
      "name": "calculator",
      "description": "Вычисляет арифметическое выражение: числа, +, -, *, /, скобки",
      "parameters": {
        "type": "object",
        "properties": {
          "expression": {
            "type": "string",
            "description": "Например: (100000 - 37500) / 3"
          }
        },
        "required": [
          "expression"
        ]
      }
    },
    {
      "name": "city_time",
      "description": "Возвращает текущее время в указанном городе",
      "parameters": {
        "type": "object",
        "properties": {
          "city": {
            "type": "string",
            "description": "Город или IANA-зона: Москва, Токио, Europe/Moscow"
          }
        },
        "required": [
          "city"
        ]
      }
    },
    {
      "name": "weather_forecast",
      "description": "Прогноз погоды по городу на 1–7 дней: даты, минимальная и максимальная температура, вероятность осадков. Данные Open-Meteo.",
      "parameters": {
        "type": "object",
        "properties": {
          "city": {
            "type": "string",
            "description": "Город на русском или английском, например: Саранск",
            "minLength": 1
          },
          "days": {
            "type": "integer",
            "description": "Сколько дней прогноза: от 1 до 7",
            "minimum": 1,
            "maximum": 7,
            "default": 3
          },
          "units": {
            "type": "string",
            "description": "Единицы температуры",
            "enum": [
              "celsius",
              "fahrenheit"
            ],
            "default": "celsius"
          }
        },
        "required": [
          "city"
        ],
        "additionalProperties": false
      }
    }
  ]
}
```

## Ответы модели

**Вопрос:** Посмотри через инструмент weather_forecast прогноз погоды в Саранске на 3 дня. Какая минимальная температура ожидается завтра? Если она ниже нуля, ответь «нужна тёплая куртка», иначе ответь «куртка не нужна».

**Ответ:** Завтра, 30 ноября, минимальная температура в Саранске ожидается −7 °C. Так как она ниже нуля, ответ: нужна тёплая куртка.

## Таймлайн вызовов

| Время | Инструмент | Источник | Аргументы | Результат | Статус |
|---|---|---|---|---|---|
| 15:36:28 | `weather_forecast` | weather | `{"city": "Саранск", "days": 3}` | {"city":"Саранск","country":"Россия","timezone":"Europe/Moscow","unit":"°C","source":"open-meteo.com","retrieved_at":"2026-11-29T12:36:28.098660136Z","days":[{"date":"2026-11-29"," | ok |

