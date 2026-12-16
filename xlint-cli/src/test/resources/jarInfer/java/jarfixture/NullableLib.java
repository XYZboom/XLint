package jarfixture;

public class NullableLib {
    public String textField;

    public String maybeNull() {
        return null;
    }

    public String getText() {
        return "fixture";
    }

    public int use(String value) {
        return value.length();
    }
}
