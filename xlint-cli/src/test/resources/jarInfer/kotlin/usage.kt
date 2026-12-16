import jarfixture.NullableLib

fun readNullable(lib: NullableLib): String? = lib.maybeNull()

fun readText(lib: NullableLib): String = lib.getText()
