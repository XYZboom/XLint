package sourceNullability;

public class Sample {
    public String field = "value";
    public String nullableField = null;

    public String nullableReturn() {
        return null;
    }

    public String nonNullReturn() {
        return "ok";
    }

    public String unknownReturn(String value) {
        return value;
    }

    public String getField() {
        return field;
    }

    public String getNullableField() {
        return nullableField;
    }

    public void useParam(String value) {
        value.length();
    }

    public void checkParam(String value) {
        if (value == null) {
            return;
        }
        value.length();
    }
}
