package nested;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public interface Callbacks<T> {
    class Loader<E> {}
    class Pair<A, B> {}

    void onLoadFinished(@NotNull Loader<T> loader, T data);
    void onLoadFinished(@NotNull Loader<T> loader, @Nullable String data);
    T wrapped();
    void compatible(@NotNull Loader<@Nullable String> loader);
    void platform(Loader<String> loader);
    void platformOuterOnly(Loader<@Nullable String> loader);
    void deep(@NotNull Pair<@NotNull String, @NotNull Loader<@Nullable String>> pair);
    @NotNull Loader<? extends @NotNull String> result();
    @NotNull Loader<? extends @Nullable String> safeResult();
    @NotNull Loader<? super @Nullable String> sink();
    @NotNull Loader<? super @NotNull String> safeSink();
    @NotNull Loader<@Nullable String> invariant();
    @NotNull Producer<@Nullable String> safeProducer();
    @NotNull Consumer<@Nullable String> consumer();
}
