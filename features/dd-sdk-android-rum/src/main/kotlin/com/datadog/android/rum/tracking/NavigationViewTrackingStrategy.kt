/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.tracking

import android.app.Activity
import android.os.Bundle
import android.view.View
import androidx.annotation.IdRes
import androidx.annotation.MainThread
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.Navigation
import androidx.navigation.fragment.NavHostFragment
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.internal.attributes.ViewScopeInstrumentationType
import com.datadog.android.internal.attributes.enrichWithConstantAttribute
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.internal.RumFeature
import com.datadog.android.rum.internal.tracking.startDialogFragmentGesturesTracking
import com.datadog.android.rum.internal.utils.resolveViewName
import com.datadog.android.rum.internal.utils.runIfValid
import java.util.WeakHashMap

/**
 * A [ViewTrackingStrategy] that will track [Fragment]s within a NavigationHost
 * as RUM Views.
 *
 * @param navigationViewId the id of the NavHost view within the hosting [Activity].
 * @param trackArguments whether to track navigation arguments
 * @param componentPredicate the predicate to keep/discard/rename the tracked [NavDestination]s
 */
class NavigationViewTrackingStrategy(
    @IdRes private val navigationViewId: Int,
    private val trackArguments: Boolean,
    private val componentPredicate: ComponentPredicate<NavDestination> = AcceptAllNavDestinations()
) :
    ActivityLifecycleTrackingStrategy(),
    ViewTrackingStrategy,
    NavController.OnDestinationChangedListener {

    private var startedActivity: Activity? = null

    private val lifecycleCallbackRefs =
        WeakHashMap<Activity, DialogGesturesFragmentLifecycleCallbacks>()

    // region ActivityLifecycleTrackingStrategy

    @MainThread
    override fun onActivityStarted(activity: Activity) {
        super.onActivityStarted(activity)
        startedActivity = activity
        startTracking()
    }

    @MainThread
    override fun onActivityStopped(activity: Activity) {
        super.onActivityStopped(activity)
        stopTracking()
        startedActivity = null
    }

    @MainThread
    override fun onActivityPaused(activity: Activity) {
        super.onActivityPaused(activity)
        val rumMonitor = withSdkCore { GlobalRumMonitor.get(it) }
        activity.findNavControllerOrNull(navigationViewId)?.currentDestination?.let {
            rumMonitor?.stopView(it)
        }
    }

    // endregion

    // region OnDestinationChangedListener

    override fun onDestinationChanged(
        controller: NavController,
        destination: NavDestination,
        arguments: Bundle?
    ) {
        val rumMonitor = withSdkCore { GlobalRumMonitor.get(it) }
        componentPredicate.runIfValid(destination, internalLogger) {
            val attributes = if (trackArguments) {
                arguments.convertToRumViewAttributes().toMutableMap()
            } else {
                mutableMapOf()
            }

            attributes.enrichWithConstantAttribute(ViewScopeInstrumentationType.Native.FRAGMENT)

            val viewName = componentPredicate.resolveViewName(destination)
            rumMonitor?.startView(destination, viewName, attributes)
        }
    }

    // endregion

    // region Setup

    /**
     * Starts tracking on current activity.
     *
     * This is automatically called when activity starts. If using static navigation setup, with
     * navigation container in XML layout, there's no need to call it manually. However, if using
     * dynamic navigation setup where navigation controller is created programmatically, then this
     * function must be called after navigation controller is injected into view hierarchy.
     * Regardless of the usage, the function always relies on view ID provided with the constructor.
     *
     * Calling it again for an already tracked activity replaces the previous registration.
     *
     * If activity is stopped, the function will return immediately without starting tracking.
     */
    fun startTracking() {
        val activity = startedActivity ?: return

        withSdkCore { sdkCore ->
            val rumFeature = sdkCore
                .getFeature(Feature.RUM_FEATURE_NAME)
                ?.unwrap<RumFeature>()
            val fragmentActivity = activity as? FragmentActivity
            val navController = activity.findNavControllerOrNull(navigationViewId)
            if (fragmentActivity != null && navController != null && rumFeature != null) {
                lifecycleCallbackRefs.remove(fragmentActivity)?.let { previousCallbacks ->
                    fragmentActivity.supportFragmentManager
                        .unregisterFragmentLifecycleCallbacks(previousCallbacks)
                    navController.removeOnDestinationChangedListener(this)
                }
                val dialogGesturesCallbacks = DialogGesturesFragmentLifecycleCallbacks(rumFeature, sdkCore)
                fragmentActivity.supportFragmentManager
                    .registerFragmentLifecycleCallbacks(dialogGesturesCallbacks, true)
                lifecycleCallbackRefs[fragmentActivity] = dialogGesturesCallbacks
                navController.addOnDestinationChangedListener(this)
            }
        }
    }

    /**
     * Stops tracking current activity.
     *
     * This is automatically called when activity stops. If using static navigation setup, with
     * navigation container in XML layout, there's no need to call it manually. Even with dynamic
     * navigation setup where navigation controller is created programmatically, default behavior
     * should be enough. But the function is here in case tracking needs to be managed outside of
     * the default activity lifecycle. In this case note that it's possible to
     * call [startTracking] and [stopTracking] multiple times in succession.
     *
     * If activity is stopped, the function will return immediately.
     */
    fun stopTracking() {
        val activity = startedActivity ?: return
        activity.findNavControllerOrNull(navigationViewId)?.let {
            it.removeOnDestinationChangedListener(this)
            @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
            val isFragmentActivity = FragmentActivity::class.java.isAssignableFrom(activity::class.java)
            if (isFragmentActivity) {
                lifecycleCallbackRefs.remove(activity)?.let { callbacks ->
                    (activity as FragmentActivity).supportFragmentManager
                        .unregisterFragmentLifecycleCallbacks(callbacks)
                }
            }
        }
    }

    // endregion

    // region Internal

    @Suppress("SwallowedException")
    private fun Activity.findNavControllerOrNull(@IdRes viewId: Int): NavController? {
        return try {
            val navController = if (this is FragmentActivity) {
                findNavControllerFromNavHostFragmentOrNull(viewId)
            } else {
                null
            }
            navController ?: Navigation.findNavController(this, viewId)
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: IllegalStateException) {
            null
        }
    }

    private fun FragmentActivity.findNavControllerFromNavHostFragmentOrNull(
        @IdRes viewId: Int
    ): NavController? {
        val navHostFragment = supportFragmentManager.findFragmentById(viewId) as? NavHostFragment
        return navHostFragment?.navController
    }

    // endregion

    // region Internal

    // endregion

    internal class DialogGesturesFragmentLifecycleCallbacks(
        private val rumFeature: RumFeature,
        private val sdkCore: SdkCore
    ) : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
            super.onFragmentViewCreated(fm, f, v, savedInstanceState)
            rumFeature.startDialogFragmentGesturesTracking(f, sdkCore)
        }
    }
}
