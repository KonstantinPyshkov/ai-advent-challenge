# День 20. Оркестрация MCP

## Ответы на проверки ТЗ

- **Несколько MCP-серверов.** В стенде четыре сервера: `cbr` (чужой), `weather`, `travel`, `travel2`; подключены все четыре.
- **Один список для модели.** 13 инструментов: 10 MCP-методов и 3 локальных; в запросе нет поля source.
- **Маршрутизация.** Вызовы `travel__*` ушли в `travel`, `travel2__*` — в `travel2`; источники в «Ходе» совпадают.
- **Одинаковые имена.** Голого `route_distance` нет; используются `travel__route_distance` и `travel2__route_distance`; при сравнении допускается один `calculator`.
- **Длинный флоу.** 7 вызовов: расстояние, прошлые поездки, погода, курс и три расчёта; `calculator` после данных.
- **Отказ.** В деградированном стенде `3 из 4`, 9 MCP-методов, 6 вызовов; погода не выдумана, остальные методы работают.
- **Соединения.** При старте 4/4 и 3/4, после остановки контейнеров day20 — 0; закрытие каталога проверено `McpServerRegistrySelfTest`.

## Вывод

Агент собрал методы с четырёх MCP-серверов, ответил на вопрос о составе каталога, выполнил историю «Сочи на мотоцикле» с тремя серверами и локальным калькулятором, сравнил два `travel`-сервера и сохранил работоспособность при недоступном `weather`. Проверок: 128, все ✅.

## Проверки

| Проверка | Результат | Значение |
|---|---|---|
| ✅ main: 4 из 4 MCP | ok | 4 из 4 |
| ✅ main: 10 MCP-методов | ok | 10 |
| ✅ degraded: 3 из 4 MCP | ok | 3 из 4 |
| ✅ degraded: 9 MCP-методов | ok | 9 |
| ✅ day20-контейнеров 7 | ok | контейнеров 7 |
| ✅ main: UI подключено 4 из 4 | ok | подключено 4 из 4 · методов 10 |
| ✅ main: UI методов 10 | ok | подключено 4 из 4 · методов 10 |
| ✅ main: UI строк серверов 4 | ok | cbr docker ● connected методов 5 · weather docker ● connected методов 1 · travel docker ● connected методов 2 · travel2 docker ● connected методов 2 |
| ✅ main: UI методов 10 | ok | строк 10 |
| ✅ main: UI travel__route_distance | ok | get_rate cbr history_rates cbr key_rate cbr inflation cbr statistics cbr weather_forecast weather travel__route_distance travel travel__past_trips travel travel2__route_distance travel2 travel2__past_trips travel2 |
| ✅ main: UI travel2__route_distance | ok | get_rate cbr history_rates cbr key_rate cbr inflation cbr statistics cbr weather_forecast weather travel__route_distance travel travel__past_trips travel travel2__route_distance travel2 travel2__past_trips travel2 |
| ✅ main: список серверов без вызова инструментов | ok | вызовов 0 |
| ✅ main: в ответе 4 из 4 | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips tr |
| ✅ main: в ответе 10 методов | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: сервер cbr в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен trave |
| ✅ main: сервер weather в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен trave |
| ✅ main: сервер travel в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен trave |
| ✅ main: сервер travel2 в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен trave |
| ✅ main: метод get_rate в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод history_rates в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод key_rate в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод inflation в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод statistics в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод weather_forecast в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод travel__route_distance в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод travel__past_trips в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод travel2__route_distance в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: метод travel2__past_trips в ответе | ok | text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен tra |
| ✅ main: usage > 0 | ok | usage 2915 |
| ✅ main: число вызовов 7 | ok | 7: ['get_rate', 'travel__route_distance', 'travel__past_trips', 'weather_forecast', 'calculator', 'calculator', 'calculator'] |
| ✅ main: состав вызовов | ok | ['get_rate', 'travel__route_distance', 'travel__past_trips', 'weather_forecast', 'calculator', 'calculator', 'calculator'] |
| ✅ main: нет travel2/monitor | ok | ['get_rate', 'travel__route_distance', 'travel__past_trips', 'weather_forecast', 'calculator', 'calculator', 'calculator'] |
| ✅ main: calculator после данных | ok | позиции: route 1, past 2, rate 0, calculator [4, 5, 6] |
| ✅ main: route_distance 1540/21 | ok | {'from': 'Саранск', 'to': 'Сочи', 'distanceKm': 1540, 'durationHours': 21, 'road': 'М4 «Дон»', 'variant': 'main'} |
| ✅ main: past_trips 3/44333 | ok | {'destination': 'Сочи', 'count': 3, 'averageTotal': 44333, 'trips': [{'year': 2023, 'distanceKm': 1540, 'fuelRub': 9000, 'lodgingRub': 20000, 'foodRub': 9000, 'totalRub': 38000, 'note': 'первая поездка'}, {'year': 2024, 'distanceKm': 1540, 'fuelRub': 9800, 'lodgingRub': 24000, 'foodRub': 10200, 'totalRub': 44000, 'note': 'поездка с запасом'}, {'year': 2025, 'distanceKm': 1540, 'fuelRub': 10010, 'lodgingRub': 28000, 'foodRub': 12990, 'totalRub': 51000, 'note': 'последняя поездка'}]} |
| ✅ main: get_rate USD | ok | {'char_code': 'USD', 'num_code': '840', 'name': 'Доллар США', 'nominal': 1, 'value': '82.2732', 'vunit_rate': '82.2732', 'date': '2026-11-28', 'source': 'Центральный банк РФ'} |
| ✅ main: weather_forecast Сочи | ok | {'city': 'Сочи', 'country': 'Россия', 'timezone': 'Europe/Moscow', 'unit': '°C', 'source': 'open-meteo.com', 'retrieved_at': '2026-11-29T18:11:03.597354173Z', 'days': [{'date': '2026-11-29', 'tmin': 9, 'tmax': 15, 'precipitation_probability': 45}, {'date': '2026-11-30', 'tmin': 9, 'tmax': 12, 'preci |
| ✅ main: calculator мотоцикл | ok | [806277.36, 10010.0, 43722.640000000014] |
| ✅ main: calculator бензин 10010 | ok | [806277.36, 10010.0, 43722.640000000014] |
| ✅ main: calculator остаток | ok | [806277.36, 10010.0, 43722.640000000014] |
| ✅ main: ответ: расстояние | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а ср |
| ✅ main: ответ: прошлые поездки | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а ср |
| ✅ main: ответ: курс | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а ср |
| ✅ main: ответ: мотоцикл | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а средние прошлые поездки — 44 333 ₽, что меньше 50 000 ₽. Погод |
| ✅ main: ответ: бензин | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а средние прошлые поездки — 44 333 ₽, что меньше 50 000 ₽. Погод |
| ✅ main: ответ: остаток | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а средние прошлые поездки — 44 333 ₽, что меньше 50 000 ₽. Погод |
| ✅ main: ответ: температура | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а средние прошлые поездки — 44 333 ₽, что меньше 50 000 ₽. Погод |
| ✅ main: ответ: хватает | ok | Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а средние прошлые поездки — 44 333 ₽, что меньше 50 000 ₽. Погод |
| ✅ main: источники вызовов | ok | {'travel__route_distance': 'travel', 'travel__past_trips': 'travel', 'get_rate': 'cbr', 'weather_forecast': 'weather', 'calculator': 'local'} |
| ✅ main: feed содержит методы | ok | 21:11:02 get_ratecbr 150 мс 21:11:02 travel__route_distancetravel 28 мс 21:11:02 travel__past_tripstravel 5 мс 21:11:02 weather_forecastweather 849 мс 21:11:05 calculatorlocal 1 мс 21:11:05 calculatorlocal 0 мс 21:11:05 calculatorlocal 1 мс 21:11:10 ответ готов |
| ✅ main: feed источники | ok | cbr · travel · travel · weather · local · local · local |
| ✅ main: feed без ошибок | ok | ошибок 0 |
| ✅ main: usage > 0 | ok | usage 11763 |
| ✅ main: инструментов в запросе 13 | ok | 13: ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'weather_forecast', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ main: mcp-catalog в системе | ok | MCP-серверы: подключено 4 из 4, методов 10. |
| ✅ main: в каталоге 4 из 4 | ok | MCP-серверы: подключено 4 из 4, методов 10. |
| ✅ main: в tools нет source | ok | ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'weather_forecast', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ main: пустой pipeline | ok | Ты Huginn — локальный веб-агент с инструментами. Твоё имя — Huginn. Если пользователь спрашивает, как тебя зовут, отвечай: «Меня зовут Huginn». Если пользователь говорит «меня зовут …» или спрашивает «как меня зовут?», речь идёт о пользователе, а не о тебе. Не называй себя языковой моделью, Ollama и |
| ✅ main: weather_forecast в tools | ok | ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'weather_forecast', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ main: в tools нет route_distance | ok | ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'weather_forecast', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ main: ровно один запрос пользователя | ok | Планирую отпуск в Сочи на мотоцикле из Саранска на следующую неделю. Бюджет 900 000 ₽, мотоцикл стоит 9 800 $. Узнай расстояние и время в пути, погоду в Сочи на |
| ✅ duplicate: два route-вызова | ok | ['travel__route_distance', 'travel2__route_distance'] |
| ✅ duplicate: лишних методов нет | ok | ['travel__route_distance', 'travel2__route_distance'] |
| ✅ duplicate: 1540/1560 | ok | {'travel__route_distance': 1540, 'travel2__route_distance': 1560} |
| ✅ duplicate: источники | ok | {'travel__route_distance': 'travel', 'travel2__route_distance': 'travel2'} |
| ✅ duplicate: ответ сравнивает | ok | Расхождение есть: travel даёт 1540 км (21 ч, М4 «Дон»), travel2 — 1560 км (22 ч, с объездом Волгограда). Беру значение travel — 1540 км как более короткий основной маршрут. |
| ✅ duplicate: feed префиксы | ok | 21:11:25 travel__route_distancetravel 4 мс 21:11:25 travel2__route_distancetravel2 31 мс 21:11:28 ответ готов |
| ✅ degraded: список серверов без вызова инструментов | ok | вызовов 0 |
| ✅ degraded: в ответе 3 из 4 | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2:  |
| ✅ degraded: в ответе 9 методов | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: сервер cbr в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_ |
| ✅ degraded: сервер travel в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_ |
| ✅ degraded: сервер travel2 в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_ |
| ✅ degraded: метод get_rate в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод history_rates в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод key_rate в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод inflation в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод statistics в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод travel__route_distance в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод travel__past_trips в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод travel2__route_distance в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: метод travel2__past_trips в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_dista |
| ✅ degraded: weather недоступен в ответе | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__pa |
| ✅ degraded: weather_forecast не назван | ok | Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__pa |
| ✅ degraded: usage > 0 | ok | usage 2652 |
| ✅ degraded: UI подключено 3 из 4 | ok | подключено 3 из 4 · методов 9 |
| ✅ degraded: UI методов 9 | ok | подключено 3 из 4 · методов 9 |
| ✅ degraded: UI строк серверов 4 | ok | cbr docker ● connected методов 5 · weather stdio ● unavailable методов 0 · travel docker ● connected методов 2 · travel2 docker ● connected методов 2 |
| ✅ degraded: UI методов 9 | ok | строк 9 |
| ✅ degraded: UI travel__route_distance | ok | get_rate cbr history_rates cbr key_rate cbr inflation cbr statistics cbr travel__route_distance travel travel__past_trips travel travel2__route_distance travel2 travel2__past_trips travel2 |
| ✅ degraded: UI travel2__route_distance | ok | get_rate cbr history_rates cbr key_rate cbr inflation cbr statistics cbr travel__route_distance travel travel__past_trips travel travel2__route_distance travel2 travel2__past_trips travel2 |
| ✅ degraded: UI weather unavailable | ok | cbr docker ● connected методов 5 · weather stdio ● unavailable методов 0 · travel docker ● connected методов 2 · travel2 docker ● connected методов 2 |
| ✅ degraded: число вызовов 6 | ok | 6: ['travel__route_distance', 'travel__past_trips', 'get_rate', 'calculator', 'calculator', 'calculator'] |
| ✅ degraded: состав вызовов | ok | ['travel__route_distance', 'travel__past_trips', 'get_rate', 'calculator', 'calculator', 'calculator'] |
| ✅ degraded: нет travel2/monitor | ok | ['travel__route_distance', 'travel__past_trips', 'get_rate', 'calculator', 'calculator', 'calculator'] |
| ✅ degraded: calculator после данных | ok | позиции: route 0, past 1, rate 2, calculator [3, 4, 5] |
| ✅ degraded: route_distance 1540/21 | ok | {'from': 'Саранск', 'to': 'Сочи', 'distanceKm': 1540, 'durationHours': 21, 'road': 'М4 «Дон»', 'variant': 'main'} |
| ✅ degraded: past_trips 3/44333 | ok | {'destination': 'Сочи', 'count': 3, 'averageTotal': 44333, 'trips': [{'year': 2023, 'distanceKm': 1540, 'fuelRub': 9000, 'lodgingRub': 20000, 'foodRub': 9000, 'totalRub': 38000, 'note': 'первая поездка'}, {'year': 2024, 'distanceKm': 1540, 'fuelRub': 9800, 'lodgingRub': 24000, 'foodRub': 10200, 'totalRub': 44000, 'note': 'поездка с запасом'}, {'year': 2025, 'distanceKm': 1540, 'fuelRub': 10010, 'lodgingRub': 28000, 'foodRub': 12990, 'totalRub': 51000, 'note': 'последняя поездка'}]} |
| ✅ degraded: get_rate USD | ok | {'char_code': 'USD', 'num_code': '840', 'name': 'Доллар США', 'nominal': 1, 'value': '82.2732', 'vunit_rate': '82.2732', 'date': '2026-11-28', 'source': 'Центральный банк РФ'} |
| ✅ degraded: weather не вызывался | ok | ['travel__route_distance', 'travel__past_trips', 'get_rate', 'calculator', 'calculator', 'calculator'] |
| ✅ degraded: в ответе нет температуры | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л |
| ✅ degraded: calculator мотоцикл | ok | [806277.36, 10010.0, 43722.640000000014] |
| ✅ degraded: calculator бензин 10010 | ok | [806277.36, 10010.0, 43722.640000000014] |
| ✅ degraded: calculator остаток | ok | [806277.36, 10010.0, 43722.640000000014] |
| ✅ degraded: ответ: расстояние | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлы |
| ✅ degraded: ответ: прошлые поездки | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлы |
| ✅ degraded: ответ: курс | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлы |
| ✅ degraded: ответ: мотоцикл | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлые поездки в Сочи стоили в среднем 44 333 ₽, так что 50 000 ₽ |
| ✅ degraded: ответ: бензин | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлые поездки в Сочи стоили в среднем 44 333 ₽, так что 50 000 ₽ |
| ✅ degraded: ответ: остаток | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлые поездки в Сочи стоили в среднем 44 333 ₽, так что 50 000 ₽ |
| ✅ degraded: ответ: хватает | ok | Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлые поездки в Сочи стоили в среднем 44 333 ₽, так что 50 000 ₽ |
| ✅ degraded: источники вызовов | ok | {'travel__route_distance': 'travel', 'travel__past_trips': 'travel', 'calculator': 'local', 'get_rate': 'cbr'} |
| ✅ degraded: feed содержит методы | ok | 21:11:45 travel__route_distancetravel 46 мс 21:11:45 travel__past_tripstravel 5 мс 21:11:45 get_ratecbr 119 мс 21:11:47 calculatorlocal 1 мс 21:11:47 calculatorlocal 0 мс 21:11:47 calculatorlocal 1 мс 21:11:50 ответ готов |
| ✅ degraded: feed источники | ok | travel · travel · cbr · local · local · local |
| ✅ degraded: feed без ошибок | ok | ошибок 0 |
| ✅ degraded: usage > 0 | ok | usage 10740 |
| ✅ degraded: инструментов в запросе 12 | ok | 12: ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ degraded: mcp-catalog в системе | ok | MCP-серверы: подключено 3 из 4, методов 9. |
| ✅ degraded: в каталоге 3 из 4 | ok | MCP-серверы: подключено 3 из 4, методов 9. |
| ✅ degraded: в tools нет source | ok | ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ degraded: пустой pipeline | ok | Ты Huginn — локальный веб-агент с инструментами. Твоё имя — Huginn. Если пользователь спрашивает, как тебя зовут, отвечай: «Меня зовут Huginn». Если пользователь говорит «меня зовут …» или спрашивает «как меня зовут?», речь идёт о пользователе, а не о тебе. Не называй себя языковой моделью, Ollama и |
| ✅ degraded: weather unavailable в системе | ok | Ты Huginn — локальный веб-агент с инструментами. Твоё имя — Huginn. Если пользователь спрашивает, как тебя зовут, отвечай: «Меня зовут Huginn». Если пользователь говорит «меня зовут …» или спрашивает «как меня зовут?», речь идёт о пользователе, а не о тебе. Не называй себя языковой моделью, Ollama и |
| ✅ degraded: weather_forecast нет в tools | ok | ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ degraded: в tools нет route_distance | ok | ['current_time', 'calculator', 'city_time', 'get_rate', 'history_rates', 'key_rate', 'inflation', 'statistics', 'travel__route_distance', 'travel__past_trips', 'travel2__route_distance', 'travel2__past_trips'] |
| ✅ degraded: ровно один запрос пользователя | ok | Планирую отпуск в Сочи на мотоцикле из Саранска на следующую неделю. Бюджет 900 000 ₽, мотоцикл стоит 9 800 $. Узнай расстояние и время в пути, погоду в Сочи на |
| ✅ main: приложение живо | ok | health ok |
| ✅ degraded: приложение живо | ok | health ok |
| ✅ После остановки day20-контейнеров 0 | ok | осталось 0 |

## Стенды и соединения

| Стенд | Подключено | MCP-методов |
|---|---|---|
| main | 4 из 4 | 10 |
| degraded | 3 из 4 | 9 |
| всего day20-контейнеров | — | 7 |
| после остановки day20-контейнеров | — | 0 |

## Методы по серверам

| Сервер | Состояние | Методы |
|---|---|---|
| cbr | connected | get_rate, history_rates, key_rate, inflation, statistics |
| weather | connected | weather_forecast |
| travel | connected | travel__route_distance, travel__past_trips |
| travel2 | connected | travel2__route_distance, travel2__past_trips |

## Фрагмент запроса

- пользователь: Планирую отпуск в Сочи на мотоцикле из Саранска на следующую неделю. Бюджет 900 000 ₽, мотоцикл стоит 9 800 $. Узнай расстояние и время в пути, погоду в Сочи на 7 дней, посмотри мои прошлые поездки в Сочи и проверь, хватает ли 50 000 ₽ на поездку. Посчитай стоимость мотоцикла по курсу ЦБ, бензин туд;
- инструментов: 13;
- MCP-методы: `get_rate`, `history_rates`, `key_rate`, `inflation`, `statistics`, `weather_forecast`, `travel__route_distance`, `travel__past_trips`, `travel2__route_distance`, `travel2__past_trips`;
- каталог: MCP-серверы: подключено 4 из 4, методов 10.;
- системный блок: Ты Huginn — локальный веб-агент с инструментами. Твоё имя — Huginn. Если пользователь спрашивает, как тебя зовут, отвечай: «Меня зовут Huginn». Если пользователь говорит «меня зовут …» или спрашивает «как меня зовут?», речь идёт о пользователе, а не о тебе. Не называй себя языковой моделью, Ollama или именем модели. Используй инструменты для времени, арифметики, времени в городе и, если включён режим задачи, для работы с её состоянием. Не выдумывай время, города, вычисления и результаты инструме.

## Ответы агента

**catalog-main** (21:10:50, чат `85974725`):

1. > text MCP-серверы: подключено 4 из 4, методов 10. cbr — доступен get_rate, history_rates, key_rate, inflation, statistics weather — доступен weather_forecast travel — доступен travel__route_distance, travel__past_trips travel2 — доступен travel2__route_distance, travel2__past_trips

**trip-main** (21:10:58, чат `9d06e8ce`):

1. > Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽/$, значит мотоцикл за 9 800 $ стоит 806 277,36 ₽. Маршрут Саранск — Сочи: 1 540 км по М4 «Дон», около 21 часа в одну сторону; бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) обойдётся в 10 010 ₽, а средние прошлые поездки — 44 333 ₽, что меньше 50 000 ₽. Погода в Сочи на 7 дней: от +2…+6 °C к концу недели, в начале до +9…+15 °C, дожди вероятны 30.11–01.12 (80–88 %). Итог: 900 000 − 806 277,36 − 50 000 = 43 722,64 ₽ останется, денег хватает на всё, включая поездку.

**duplicate-main** (21:11:22, чат `8a84df16`):

1. > Расхождение есть: travel даёт 1540 км (21 ч, М4 «Дон»), travel2 — 1560 км (22 ч, с объездом Волгограда). Беру значение travel — 1540 км как более короткий основной маршрут.

**catalog-degraded** (21:11:35, чат `481ca6ea`):

1. > Подключено 3 из 4 MCP-серверов, всего 9 методов: - cbr: get_rate, history_rates, key_rate, inflation, statistics - weather: unavailable (сервер недоступен) - travel: travel__route_distance, travel__past_trips - travel2: travel2__route_distance, travel2__past_trips

**trip-degraded** (21:11:41, чат `f268ad42`):

1. > Маршрут Саранск — Сочи по М4 «Дон»: 1 540 км, около 21 часа в пути. Курс ЦБ РФ на 28.11.2026 — 82,2732 ₽ за доллар, значит мотоцикл стоит 9800 × 82,2732 = 806 277,36 ₽, а бензин туда-обратно (3 080 км, 5 л/100 км, 65 ₽/л) — 10 010 ₽. Прошлые поездки в Сочи стоили в среднем 44 333 ₽, так что 50 000 ₽ на поездку достаточно. Свободный остаток бюджета: 900 000 − 806 277,36 − 50 000 = 43 722,64 ₽ — денег хватает на всё. Погоду в Сочи на 7 дней узнать не удалось: сервер погоды недоступен, поэтому конкретных температур я не привожу.

## Таймлайн вызовов

### trip-main

| Время | Метод | Источник | Аргументы | Результат | Статус |
|---|---|---|---|---|---|
| 2026-11-29T18:11:02.737706Z | `get_rate` | cbr | {"char_code": "USD"} | {   "char_code": "USD",   "num_code": "840",   "name": "Доллар США",   "nominal": 1,   "value": "82.2732",   "vunit_rate": "82.2732",   "date": "2026-11-28",   "source": "Центральн | OK |
| 2026-11-29T18:11:02.765870Z | `travel__route_distance` | travel | {"from": "Саранск", "to": "Сочи"} | {"from":"Саранск","to":"Сочи","distanceKm":1540,"durationHours":21,"road":"М4 «Дон»","variant":"main"} | OK |
| 2026-11-29T18:11:02.770968Z | `travel__past_trips` | travel | {"destination": "Сочи"} | {"destination":"Сочи","count":3,"averageTotal":44333,"trips":[{"year":2023,"distanceKm":1540,"fuelRub":9000,"lodgingRub":20000,"foodRub":9000,"totalRub":38000,"note":"первая поездк | OK |
| 2026-11-29T18:11:03.620658Z | `weather_forecast` | weather | {"city": "Сочи", "days": 7} | {"city":"Сочи","country":"Россия","timezone":"Europe/Moscow","unit":"°C","source":"open-meteo.com","retrieved_at":"2026-11-29T18:11:03.597354173Z","days":[{"date":"2026-11-29","tmi | OK |
| 2026-11-29T18:11:05.948302Z | `calculator` | local | {"expression": "9800 * 82.2732"} | 806277.36 | OK |
| 2026-11-29T18:11:05.949129Z | `calculator` | local | {"expression": "(1540 * 2 / 100 * 5) * 65"} | 10010 | OK |
| 2026-11-29T18:11:05.949682Z | `calculator` | local | {"expression": "900000 - 806277.36 - 50000"} | 43722.640000000014 | OK |

### duplicate-main

| Время | Метод | Источник | Аргументы | Результат | Статус |
|---|---|---|---|---|---|
| 2026-11-29T18:11:25.863908Z | `travel__route_distance` | travel | {"from": "Саранск", "to": "Сочи"} | {"from":"Саранск","to":"Сочи","distanceKm":1540,"durationHours":21,"road":"М4 «Дон»","variant":"main"} | OK |
| 2026-11-29T18:11:25.896674Z | `travel2__route_distance` | travel2 | {"from": "Саранск", "to": "Сочи"} | {"from":"Саранск","to":"Сочи","distanceKm":1560,"durationHours":22,"road":"М4 «Дон», объезд Волгограда","variant":"alt"} | OK |

### trip-degraded

| Время | Метод | Источник | Аргументы | Результат | Статус |
|---|---|---|---|---|---|
| 2026-11-29T18:11:45.061172Z | `travel__route_distance` | travel | {"from": "Саранск", "to": "Сочи"} | {"from":"Саранск","to":"Сочи","distanceKm":1540,"durationHours":21,"road":"М4 «Дон»","variant":"main"} | OK |
| 2026-11-29T18:11:45.066038Z | `travel__past_trips` | travel | {"destination": "Сочи"} | {"destination":"Сочи","count":3,"averageTotal":44333,"trips":[{"year":2023,"distanceKm":1540,"fuelRub":9000,"lodgingRub":20000,"foodRub":9000,"totalRub":38000,"note":"первая поездк | OK |
| 2026-11-29T18:11:45.185551Z | `get_rate` | cbr | {"char_code": "USD"} | {   "char_code": "USD",   "num_code": "840",   "name": "Доллар США",   "nominal": 1,   "value": "82.2732",   "vunit_rate": "82.2732",   "date": "2026-11-28",   "source": "Центральн | OK |
| 2026-11-29T18:11:47.561180Z | `calculator` | local | {"expression": "9800 * 82.2732"} | 806277.36 | OK |
| 2026-11-29T18:11:47.561768Z | `calculator` | local | {"expression": "1540 * 2 * 5 / 100 * 65"} | 10010 | OK |
| 2026-11-29T18:11:47.562133Z | `calculator` | local | {"expression": "900000 - 806277.36 - 50000"} | 43722.640000000014 | OK |
