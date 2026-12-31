/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.allapps.search;

import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_MASK_ICON;

import android.content.ComponentName;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.SuggestionSpan;
import android.util.Log;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;
import android.widget.TextView.OnEditorActionListener;

import com.android.launcher3.ExtendedEditText;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.Utilities;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.lineage.trust.db.TrustDatabaseHelper;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.search.SearchAlgorithm;
import com.android.launcher3.search.SearchCallback;
import com.android.launcher3.views.ActivityContext;

import java.util.ArrayList;

/**
 * An interface to a search box that AllApps can command.
 */
public class AllAppsSearchBarController
        implements TextWatcher, OnEditorActionListener, ExtendedEditText.OnBackKeyListener {

    private static final String TAG = "AllAppsSearchBarController";
    protected ActivityContext mLauncher;
    protected SearchCallback<AdapterItem> mCallback;
    protected ExtendedEditText mInput;
    protected String mQuery;
    private String[] mTextConversions;

    protected SearchAlgorithm<AdapterItem> mSearchAlgorithm;

    private final ArrayList<AdapterItem> mSearchResults = new ArrayList<>();
    private String mAutoLaunchedQuery;

    private final SearchCallback<AdapterItem> mResultCallback = new SearchCallback<AdapterItem>() {
        @Override
        public void onSearchResult(String query, ArrayList<AdapterItem> items) {
            mCallback.onSearchResult(query, items);
            mSearchResults.clear();
            if (items != null) {
                mSearchResults.addAll(items);
            }
            maybeAutoOpenResult(query);
        }

        @Override
        public void clearSearchResult() {
            mSearchResults.clear();
            mCallback.clearSearchResult();
        }
    };

    public void setVisibility(int visibility) {
        mInput.setVisibility(visibility);
    }

    /**
     * Sets the references to the apps model and the search result callback.
     */
    public final void initialize(
            SearchAlgorithm<AdapterItem> searchAlgorithm, ExtendedEditText input,
            ActivityContext launcher, SearchCallback<AdapterItem> callback) {
        mCallback = callback;
        mLauncher = launcher;

        mInput = input;
        mInput.addTextChangedListener(this);
        mInput.setOnEditorActionListener(this);
        mInput.setOnBackKeyListener(this);
        mSearchAlgorithm = searchAlgorithm;
    }

    @Override
    public void beforeTextChanged(CharSequence charSequence, int i, int i1, int i2) {
        // Do nothing
    }

    @Override
    public void onTextChanged(CharSequence s, int start, int before, int count) {
        mTextConversions = extractTextConversions(s);
    }

    /**
     * Extract text conversions from composing text and send them for search.
     */
    public static String[] extractTextConversions(CharSequence text) {
        if (text instanceof SpannableStringBuilder) {
            SpannableStringBuilder spanned = (SpannableStringBuilder) text;
            SuggestionSpan[] suggestionSpans =
                spanned.getSpans(0, text.length(), SuggestionSpan.class);
            if (suggestionSpans != null && suggestionSpans.length > 0) {
                spanned.removeSpan(suggestionSpans[0]);
                return suggestionSpans[0].getSuggestions();
            }
        }
        return null;
    }

    @Override
    public void afterTextChanged(final Editable s) {
        mQuery = s.toString();
        if (mAutoLaunchedQuery != null && !mQuery.equalsIgnoreCase(mAutoLaunchedQuery)) {
            mAutoLaunchedQuery = null;
        }
        if (mQuery.isEmpty()) {
            mSearchAlgorithm.cancel(true);
            mCallback.clearSearchResult();
        } else {
            mSearchAlgorithm.cancel(false);
            mSearchAlgorithm.doSearch(mQuery, mTextConversions, mResultCallback);
        }
    }

    public void refreshSearchResult() {
        if (TextUtils.isEmpty(mQuery)) {
            return;
        }
        // If play store continues auto updating an app, we want to show partial result.
        mSearchAlgorithm.cancel(false);
        mSearchAlgorithm.doSearch(mQuery, mResultCallback);
    }

    @Override
    public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || (
                actionId == EditorInfo.IME_NULL && event != null
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
            if (actionId == EditorInfo.IME_NULL) {
                Log.i(TAG, "User pressed ENTER key");
            } else {
                Log.i(TAG, "User tapped ime search button");
            }
            if (!isAutoOpenEnabled()) {
                return false;
            }
            ArrayList<AdapterItem> launchable = getLaunchableResults();
            return !launchable.isEmpty() && launchResult(launchable.get(0));
        }
        return false;
    }

    private boolean isAutoOpenEnabled() {
        return LauncherPrefs.DRAWER_AUTO_OPEN.get(mLauncher.asContext());
    }

    /** Returns search result items that represent launchable apps, in ranked order. */
    private ArrayList<AdapterItem> getLaunchableResults() {
        ArrayList<AdapterItem> launchable = new ArrayList<>();
        for (AdapterItem item : mSearchResults) {
            if ((item.viewType & VIEW_TYPE_MASK_ICON) != 0
                    && item.itemInfo != null && item.itemInfo.getIntent() != null) {
                launchable.add(item);
            }
        }
        return launchable;
    }

    /** Launches the only matching app as soon as the results narrow down to it. */
    private void maybeAutoOpenResult(String query) {
        if (!isAutoOpenEnabled() || TextUtils.isEmpty(query)
                || query.equalsIgnoreCase(mAutoLaunchedQuery)
                || !query.equalsIgnoreCase(mQuery)) {
            return;
        }
        ArrayList<AdapterItem> launchable = getLaunchableResults();
        if (launchable.size() == 1) {
            launchResult(launchable.get(0));
            mAutoLaunchedQuery = query;
        }
    }

    private boolean launchResult(AdapterItem item) {
        ItemInfo info = item.itemInfo;
        if (info == null || info.getIntent() == null) {
            return false;
        }
        reset();
        ComponentName cn = info.getTargetComponent();
        if (mLauncher instanceof Launcher launcher && cn != null && TrustDatabaseHelper
                .getInstance(launcher).isPackageProtected(cn.getPackageName())) {
            launcher.startActivitySafelyAuth(null, info.getIntent(), info);
            return true;
        }
        return mLauncher.startActivitySafely(null, info.getIntent(), info) != null;
    }

    @Override
    public boolean onBackKey() {
        // Only hide the search field if there is no query
        String query = Utilities.trim(mInput.getEditableText().toString());
        if (!query.isEmpty()) {
            reset();
            return true;
        }
        return false;
    }

    /**
     * Resets the search bar state.
     */
    public void reset() {
        mSearchResults.clear();
        mAutoLaunchedQuery = null;
        mCallback.clearSearchResult();
        mInput.reset();
        mInput.clearFocus();
        mInput.hideKeyboard();
        mQuery = null;
    }

    /**
     * Focuses the search field to handle key events.
     */
    public void focusSearchField() {
        mInput.showKeyboard();
    }

    /**
     * Returns whether the search field is focused.
     */
    public boolean isSearchFieldFocused() {
        return mInput.isFocused();
    }
}
