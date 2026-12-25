package com.termux.app.update;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.Set;

/** What the install guard needs to know about an installed or a downloaded APK. */
public final class ApkFacts {

    public final String packageName;
    /** The {@code android:sharedUserId} of the manifest, if any. */
    @Nullable public final String sharedUserId;
    public final long versionCode;
    @Nullable public final String versionName;
    /** SHA-256 (lowercase hex) of every current signing certificate. */
    public final Set<String> signerDigests;
    /**
     * SHA-256 (lowercase hex) of the current signing certificate and every older one of its
     * rotation lineage (APK Signature Scheme v3); just {@link #signerDigests} without a lineage.
     */
    public final Set<String> signerHistoryDigests;

    public ApkFacts(@Nullable String packageName, @Nullable String sharedUserId, long versionCode,
                    @NonNull Set<String> signerDigests) {
        this(packageName, sharedUserId, versionCode, null, signerDigests);
    }

    public ApkFacts(@Nullable String packageName, @Nullable String sharedUserId, long versionCode,
                    @Nullable String versionName, @NonNull Set<String> signerDigests) {
        this(packageName, sharedUserId, versionCode, versionName, signerDigests, signerDigests);
    }

    public ApkFacts(@Nullable String packageName, @Nullable String sharedUserId, long versionCode,
                    @Nullable String versionName, @NonNull Set<String> signerDigests,
                    @NonNull Set<String> signerHistoryDigests) {
        this.packageName = packageName;
        this.sharedUserId = sharedUserId;
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.signerDigests = Collections.unmodifiableSet(signerDigests);
        this.signerHistoryDigests = Collections.unmodifiableSet(signerHistoryDigests);
    }

    /**
     * Whether {@code archive} may replace {@code installed}, the installed copy of {@code target};
     * null when it may, else the reason. {@code core} is this running app: every target shares its
     * user id, so an archive signed by anyone else could neither install nor be trusted next to it.
     * Android enforces the same signing key itself, but a refusal before the session is cheaper and
     * clearer. Signing key rotation is honoured: an archive signed with a newer key of a lineage
     * that includes the installed key may replace it (Android decides whether the old key granted
     * that); the other way round, an archive signed only with an older key never may. A same version code
     * is allowed (builds of one commit share it) when it is the same package signed by the same
     * certificates; an older one is a downgrade.
     */
    @Nullable
    public static UpdateFailure checkInstallable(@NonNull UpdateTarget target, @Nullable ApkFacts installed,
                                                 @NonNull ApkFacts archive, @NonNull ApkFacts core) {
        if (archive.packageName == null || !archive.packageName.equals(target.packageName)
                || (installed != null && !archive.packageName.equals(installed.packageName))) {
            return UpdateFailure.WRONG_PACKAGE;
        }
        if (!UpdateTarget.SHARED_USER_ID.equals(archive.sharedUserId)) return UpdateFailure.SHARED_USER_MISMATCH;
        if (archive.signerDigests.isEmpty() || core.signerDigests.isEmpty()
                || (installed != null && installed.signerDigests.isEmpty())
                || (installed != null && !sameOrRotatedFrom(archive, installed))
                || !sameOrRotatedFrom(archive, core)) {
            return UpdateFailure.SIGNATURE_MISMATCH;
        }
        if (installed != null && archive.versionCode < installed.versionCode) return UpdateFailure.DOWNGRADE;
        return null;
    }

    /**
     * Whether {@code archive} is signed by the same certificates as {@code other}, or by the
     * successor of its single certificate in the archive's rotation lineage.
     */
    private static boolean sameOrRotatedFrom(@NonNull ApkFacts archive, @NonNull ApkFacts other) {
        if (archive.signerDigests.equals(other.signerDigests)) return true;
        return archive.signerDigests.size() == 1 && other.signerDigests.size() == 1
                && archive.signerHistoryDigests.containsAll(other.signerDigests);
    }

}
