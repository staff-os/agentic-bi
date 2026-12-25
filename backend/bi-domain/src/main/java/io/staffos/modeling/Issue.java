package io.staffos.modeling;

/**
 * A problem found while validating a draft.
 *
 * @param level {@code error} blocks publishing, {@code warning} does not
 * @param target where it is: {@code dataset}, {@code join:r}, {@code field:pay_amount}, {@code
 *     metric:gmv} or {@code dimension:area}
 * @param message what is wrong and how to fix it, in the user's language
 */
public record Issue(String level, String target, String message) {

    public static Issue error(String target, String message) {
        return new Issue("error", target, message);
    }

    public static Issue warning(String target, String message) {
        return new Issue("warning", target, message);
    }

    public boolean blocking() {
        return "error".equals(level);
    }
}
