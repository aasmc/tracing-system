# Задание 7-review-fix — исправления независимого ревью фазы 7-0

## Владелец Java (исполнитель demo)

- Атомарно исправить second-factor session workflow на участках lookup, downstream OTP, code issuance и consumption. Допустим per-session lock/monitor с повторной проверкой; не сериализовать глобально несвязанные сессии. Barrier-controlled concurrent test: ровно один success/code, другой завершается чистой ошибкой; invalid OTP по-прежнему разрешает retry; никакого дополнительного audit success event.
- Привязать authorization-code redemption к сохранённому issuing `clientId`. Mismatch отклоняется без consumption кода или successful/misattributed audit event; правильный client может затем выполнить redeem. Добавить full-context tests.
- Запустить полный demo verify до зелёного состояния. Не изменять корневые verifier/load/README.

## Владелец live/evidence (live verifier)

- Усилить L-12 для покрытия всех детерминированно генерируемых passwords/wrong passwords/OTPs/wrong OTPs и каждого сгенерированного raw authorization/access code/token. Безопасный подход — SHA-256 secret fingerprints, выводимые только в generator summary/evidence verifier (никогда raw secrets), затем точное/tokenized сканирование логов и hashing всех текстовых JSON/attribute values, а не фильтрация по key-name. Не ослаблять существующие сканирования и не хранить raw secret ledgers.
- Записывать root+nested `HEAD` (nullable при unborn) и детерминированные source-tree hashes, покрывающие tracked, staged/unstaged и untracked non-ignored source files для каждого запуска. Включить provenance в run.json/evidence summary и проверить эквивалентность post-commit source content.
- После исправлений запустить static/generator/Compose checks. Не запускать финальные три live smoke runs, пока не завершены исправления Java и README и оркестратор не выдал этот пакет.
- Записать `reports/7-review-fix.md` с red reasons, scan coverage и provenance mechanism. Никаких commit/KB/фаз 7-1…7-6.

Предыдущие три live runs являются только доказательствами разработки, а не финальной приёмки исправленного дерева.
