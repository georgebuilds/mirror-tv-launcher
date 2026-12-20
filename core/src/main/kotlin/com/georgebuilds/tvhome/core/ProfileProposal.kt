package com.georgebuilds.tvhome.core

/** The order in which unavailable targets are reported during review. */
data class ProfileReviewOrder(
    val targets: List<String>,
    val hidden: List<String>,
    val shown: List<String>,
) {
    companion object {
        fun effective(profile: HomeProfile): ProfileReviewOrder =
            ProfileReviewOrder(
                if (profile.sections.isNotEmpty()) profile.sections.flatMap { it.items } else profile.order,
                profile.hidden.toList(),
                profile.shown.toList(),
            )

        fun imported(profile: ProfileImport): ProfileReviewOrder =
            ProfileReviewOrder(
                if (profile.sections.isNotEmpty()) profile.sections.flatMap { it.items } else profile.order,
                profile.hidden,
                profile.shown,
            )
    }
}

/** A proposed document and the effective layout to compare on this TV. */
data class ProfileProposal(
    val document: FleetDocument,
    val profile: HomeProfile,
    val reviewOrder: ProfileReviewOrder = ProfileReviewOrder.effective(profile),
    val phonePatch: ProfilePatch? = null,
) {
    companion object {
        fun localImport(
            imported: ProfileImport,
            fromEditor: Boolean,
            current: HomeProfile,
            identity: DeviceIdentity,
            installedIds: List<String>,
            keys: ResolvedKeys,
        ): ProfileProposal {
            val document = imported.proposeDocument(current, installedIds, keys)
            val sent = FleetProfile.resolve(document, identity)
            // An editor send without fleet fields edits the resolved layout of this TV.
            val patch = if (fromEditor && !imported.hasFleetFields) {
                FleetProfile.phoneEditPatch(current, sent, installedIds, keys)
            } else null
            val proposed = patch?.let { FleetProfile.apply(current, it) } ?: sent
            val reviewOrder = if (document.devices.isNotEmpty()) {
                ProfileReviewOrder.effective(proposed)
            } else {
                ProfileReviewOrder.imported(imported)
            }
            return ProfileProposal(document, proposed, reviewOrder, patch)
        }

        /**
         * Build a fetched proposal against the document resolved for the requested identity.
         * Staged review supplies its non-conflicting override. Test and Connect supply the whole
         * local override, including when the requested TV name differs from the active one.
         */
        fun remote(
            imported: ProfileImport,
            currentDocument: FleetDocument,
            identity: DeviceIdentity,
            localOverride: ProfilePatch,
            installedIds: List<String>,
            catalog: List<ResolvedCatalogEntry>,
        ): ProfileProposal {
            val baseline = FleetProfile.resolve(currentDocument, identity)
            val keys = TargetResolver.resolve(baseline.allKeys, catalog)
            val document = imported.proposeDocument(baseline, installedIds, keys)
            val remote = FleetProfile.resolve(document, identity)
            return ProfileProposal(document, FleetProfile.apply(remote, FleetProfile.prune(localOverride, remote)))
        }
    }
}
