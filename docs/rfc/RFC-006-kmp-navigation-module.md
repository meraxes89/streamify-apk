# RFC 006: `:streamify-navigation` KMP Module Boundary

**Status**: Accepted — implemented in [ADR-016](../adr/ADR-016-streamify-navigation-module.md) (tracking issue #355). See the [RFC index](README.md).  
**RFC ID**: 006  
**Supersedes**: [RFC-003](RFC-003-kmp-spatial-navigation.md)  
**Tracking Issue**: [#355](https://github.com/meraxes89/streamify-apk/issues/355)  
**Authors**: Streamify Core Engineering  
**Scope**: `streamify-modules/navigation/` (`S24`), `composeApp/` (`S01`–`S05`)

---

## 1. Summary

Replaces the removed in-app `enableSpatialNavigation` beta (`RFC-003`) with a standalone KMP library module (`:streamify-navigation`, `com.streamify.navigation`) that owns navigation mechanism—motion resolution, reactive chrome derivation, stable `NavHost` wrapping, shared-element scopes, and predictive back—while `composeApp` owns all `@Serializable` routes, graphs, and `AppScreenPolicies`.

## 2. Why RFC-003 Failed

1. **Back-stack loss**: threading a runtime flag into `NavGraphBuilder` changed `NavHost` lambda identity and caused `NavControllerImpl.setGraph` to clear saved back stacks.
2. **Target-only pop axis**: `appComposable<T>` read only the target destination's policy, playing the returned-to screen's axis on pop instead of the outgoing screen's axis.
3. **Hidden feature flag**: shipping a DataStore toggle in Settings created two divergent navigation codepaths without solving graph identity.

## 3. Rejected Alternatives

- **Keep navigation inside `composeApp/ui/navigation/`**: rejected because `composeApp` mixed route definitions with transition mechanics and lacked an isolated `commonTest` surface.
- **Adopt Decompose**: rejected due to invasive rewrite of all 5 graphs and 28 `@Serializable` destinations.

## 4. Module Boundary

- **`:streamify-navigation` (`S24`)**: `MotionKind`, `ChromePolicy`, `ScreenPolicy`, `PolicyResolver`, `MotionResolver`, `NavigationCapability`, `StreamifyNavHost`, `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `HeroKey`, `Modifier.sharedHero`, `PlatformPredictiveBackHandler`, `settlePredictiveRelease`.
- **`composeApp` (`S01`–`S05`)**: `@Serializable` destinations, `AppScreenPolicies`, `ForceDarkContent` wrapping, and shell chrome layout.
