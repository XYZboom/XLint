open class Component
class Recycler : Component()
class MealLink
class CredentialManager
typealias OptionalRecycler = Recycler?

fun casts(component: Component?, known: Component) {
    val x = JavaApi.comp() as Recycler
    val nullable = JavaApi.comp() as Recycler?
    val safe = JavaApi.comp() as? Recycler
    val r: Recycler? = JavaApi.comp() as Recycler?
    val required: Component? = (JavaApi.comp()) as Recycler
    val fromNullable = component as Recycler
    val fromNonNull: Recycler? = known as Recycler
    val alias = JavaApi.comp() as OptionalRecycler
    val list = JavaApi.list() as List<String>
    val nullableList = JavaApi.list() as List<String>?
}

fun androidCasts(api: JavaApi) {
    api.let {
        val before = it.tag as MealLink
        val after = it.tag as MealLink? ?: return@let
    }
    val before: CredentialManager = api.getSystemService("credential") as CredentialManager
    val after: CredentialManager? = api.getSystemService("credential") as CredentialManager?
}
