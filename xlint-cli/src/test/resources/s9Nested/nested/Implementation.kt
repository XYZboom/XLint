package nested

import nested.Callbacks.Loader
import nested.Callbacks.Pair

interface Producer<out E>
interface Consumer<in E>
class NowItem

abstract class Implementation : Callbacks<List<NowItem>?> {
    override fun onLoadFinished(loader: Loader<List<NowItem>>, data: List<NowItem>) {}
    override fun wrapped(): List<NowItem?>? = null
    override fun compatible(loader: Loader<String?>) {}
    override fun platform(loader: Loader<String>?) {}
    override fun platformOuterOnly(loader: Loader<String?>) {}
    override fun deep(pair: Pair<String, Loader<String>>) {}
    override fun result(): Loader<out String?> = TODO()
    override fun safeResult(): Loader<out String> = TODO()
    override fun sink(): Loader<in String> = TODO()
    override fun safeSink(): Loader<in String?> = TODO()
    override fun invariant(): Loader<String> = TODO()
    override fun safeProducer(): Producer<String> = TODO()
    override fun consumer(): Consumer<String> = TODO()
}
