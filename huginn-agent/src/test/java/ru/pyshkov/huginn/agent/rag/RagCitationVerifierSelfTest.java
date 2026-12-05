package ru.pyshkov.huginn.agent.rag;

/** Самотест строгой сверки цитат по полному тексту чанка. */
public final class RagCitationVerifierSelfTest {

    private static final RagCitationVerifier VERIFIER = new RagCitationVerifier();

    public static void main(String[] args) {
        exactMatch();
        whitespaceAndLineBreaks();
        quotesAndYo();
        caseMatters();
        ellipsisAndParaphraseFail();
        emptyQuote();
        System.out.println("RagCitationVerifierSelfTest OK");
    }

    private static void exactMatch() {
        assertVerified("Москва основана в 1147 году",
                "Город на реке. Москва основана в 1147 году. Далее.");
    }

    private static void whitespaceAndLineBreaks() {
        assertVerified("Москва   основана\nв 1147\u00A0году",
                "Москва основана в 1147 году.");
    }

    private static void quotesAndYo() {
        assertVerified("«Путёвка стоит 411366 ₽»",
                "Путёвка стоит 411366 ₽. Это цена.");
        assertVerified("Путёвка стоит 411366 ₽",
                "«Путёвка стоит 411366 ₽» — так в тексте.");
    }

    private static void caseMatters() {
        RagCitationVerifier.Verification result =
                VERIFIER.verify("москва основана", "Москва основана в 1147 году.");
        require(!result.verified(), "регистр проигнорирован");
        require(RagCitationVerifier.NOT_FOUND_REASON.equals(result.reason()),
                "reason=" + result.reason());
    }

    private static void ellipsisAndParaphraseFail() {
        assertNotVerified("Москва основана…", "Москва основана в 1147 году.");
        assertNotVerified("Москва основана в 1147 году...",
                "Москва основана в 1147 году.");
        assertNotVerified("Москва заложена в 1147 году",
                "Москва основана в 1147 году.");
        assertNotVerified("tool_calls tool_name",
                "Поля tool_calls и tool_name описаны в ответе.");
    }

    private static void emptyQuote() {
        RagCitationVerifier.Verification empty = VERIFIER.verify("  ", "Текст.");
        require(!empty.verified(), "пустая цитата подтверждена");
        require(RagCitationVerifier.EMPTY_REASON.equals(empty.reason()),
                "reason=" + empty.reason());
        RagCitationVerifier.Verification quote = VERIFIER.verify("« »", "Текст.");
        require(!quote.verified(), "цитата из кавычек подтверждена");
        require(RagCitationVerifier.EMPTY_REASON.equals(quote.reason()),
                "reason=" + quote.reason());
        require(!VERIFIER.verify("Текст", null).verified(), "пустой чанк подтверждён");
    }

    private static void assertVerified(String quote, String chunk) {
        RagCitationVerifier.Verification result = VERIFIER.verify(quote, chunk);
        require(result.verified(), "не подтверждена: " + quote + "; reason=" + result.reason());
        require(result.reason().isEmpty(), "reason=" + result.reason());
    }

    private static void assertNotVerified(String quote, String chunk) {
        RagCitationVerifier.Verification result = VERIFIER.verify(quote, chunk);
        require(!result.verified(), "подтверждена: " + quote);
        require(RagCitationVerifier.NOT_FOUND_REASON.equals(result.reason()),
                "reason=" + result.reason());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
