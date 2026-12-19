package com.georgebuilds.tvhome.core

/**
 * How a profile's keys map onto the installed catalog.
 *
 * [keyToComponent] maps each exact key to itself and each resolved `pkg:` key to its component.
 * Unresolved `pkg:` keys are absent and keep their place in the profile. [componentToKey] gives the
 * key that controls a component, with an exact key winning over a `pkg:` key for the same
 * component; the losing `pkg:` keys are listed in [shadowed]. [packageHome] maps each installed
 * package to its single Home entry, so any `pkg:` key can be resolved against the same catalog.
 */
data class ResolvedKeys(
    val keyToComponent: Map<String, String>,
    val shadowed: List<String>,
    val componentToKey: Map<String, String>,
    val packageHome: Map<String, String> = emptyMap(),
) {
    /** The component [key] stands for on this TV, or [key] itself when it does not resolve. */
    fun canonical(key: String): String {
        if (!TargetId.isPackageTarget(key)) return key
        return packageHome[key.substring(TargetId.PACKAGE_PREFIX.length)] ?: key
    }

    /** The `pkg:` key that resolves to [component] on this TV, if there is one. */
    fun packageKeyFor(component: String): String? {
        if (packageHome.isEmpty()) return null
        val packageName = TargetId.packageOf(component) ?: return null
        return if (packageHome[packageName] == component) TargetId.packageKey(packageName) else null
    }

    /** Every key that can stand for [component]: the component and its `pkg:` key. */
    fun aliases(component: String): Set<String> =
        packageKeyFor(component)?.let { setOf(component, it) } ?: setOf(component)

    /** Whether [keys] names [component], either exactly or through its `pkg:` key. */
    fun matches(keys: Set<String>, component: String): Boolean =
        component in keys || packageKeyFor(component)?.let(keys::contains) == true

    companion object {
        /** No catalog: every key stands for itself, which is exactly the v3 behavior. */
        val NONE = ResolvedKeys(emptyMap(), emptyList(), emptyMap())
    }
}

object TargetResolver {
    /**
     * Exact component keys win. `pkg:<p>` maps to p's Home entry: Leanback candidates first, else
     * launcher candidates, each sorted by component key, and the first one is taken. Unresolved
     * `pkg:` keys stay unresolved.
     */
    fun resolve(profileKeys: Collection<String>, catalog: List<ResolvedCatalogEntry>): ResolvedKeys {
        val packageHome = homeEntries(catalog)
        val keyToComponent = linkedMapOf<String, String>()
        val componentToKey = linkedMapOf<String, String>()
        val packageKeys = mutableListOf<String>()
        for (key in profileKeys.distinct()) {
            if (TargetId.isPackageTarget(key)) {
                packageKeys += key
            } else {
                keyToComponent[key] = key
                componentToKey[key] = key
            }
        }
        val shadowed = mutableListOf<String>()
        for (key in packageKeys) {
            val component = packageHome[key.substring(TargetId.PACKAGE_PREFIX.length)] ?: continue
            keyToComponent[key] = component
            if (component in componentToKey) shadowed += key else componentToKey[component] = key
        }
        return ResolvedKeys(keyToComponent, shadowed, componentToKey, packageHome)
    }

    private fun homeEntries(catalog: List<ResolvedCatalogEntry>): Map<String, String> {
        val home = hashMapOf<String, ResolvedCatalogEntry>()
        for (entry in catalog) {
            val packageName = entry.componentKey.substringBefore('/')
            val prior = home[packageName]
            if (prior == null || preferred(entry, prior)) home[packageName] = entry
        }
        return home.mapValues { it.value.componentKey }
    }

    private fun preferred(entry: ResolvedCatalogEntry, prior: ResolvedCatalogEntry): Boolean = when {
        entry.kind != prior.kind -> entry.kind == AppKind.LEANBACK
        else -> entry.componentKey < prior.componentKey
    }

    /**
     * The key a couch edit writes for [component]: the existing profile key if one maps to it,
     * else the exact component in v3 documents, else `pkg:<package>` in v4 documents when that
     * package target resolves to [component] on this TV.
     */
    fun preferredKey(component: String, existing: ResolvedKeys, version: Int): String {
        existing.componentToKey[component]?.let { return it }
        if (version < ProfileVersion.V4) return component
        return existing.packageKeyFor(component) ?: component
    }

    /**
     * Whether a `pkg:` target in one of [hidden] and [shown] names the same package as any entry
     * in the other. Exact components of one package may still differ between the two lists.
     */
    fun hasPackageConflict(hidden: Collection<String>, shown: Collection<String>): Boolean =
        crosses(hidden, shown) || crosses(shown, hidden)

    private fun crosses(targets: Collection<String>, others: Collection<String>): Boolean {
        val packages = targets.filter(TargetId::isPackageTarget).mapTo(hashSetOf()) { TargetId.packageOf(it) }
        return others.any { TargetId.packageOf(it) in packages }
    }
}
