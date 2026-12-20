package kotlinInheritNullability

class Sub : JavaBase() {
    override fun platformParam(value: String) {}

    override fun platformReturn(): String = ""
}
