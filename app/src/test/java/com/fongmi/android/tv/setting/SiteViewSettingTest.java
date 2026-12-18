package com.fongmi.android.tv.setting;

import android.app.Application;

import com.fongmi.android.tv.bean.Style;
import com.github.catvod.Init;
import com.github.catvod.utils.Prefers;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = 28, application = Application.class)
public class SiteViewSettingTest {

    private static final String KEY = "site_view_choice";

    @Before
    public void resetPreferences() {
        Init.set(RuntimeEnvironment.getApplication());
        Prefers.getPrefers().edit().clear().commit();
    }

    @Test
    public void defaultIsFollowSourceAndKeepsTheSiteRatio() {
        assertEquals(SiteViewSetting.FOLLOW_SOURCE, SiteViewSetting.get("siteA"));
        assertFalse(Prefers.getPrefers().contains(KEY));
        assertEquals(Style.rect().getRatio(),
                SiteViewSetting.apply("siteA", Style.rect()).getRatio(), 0.0001f);
    }

    @Test
    public void switchingBackToFollowSourceDropsTheRecord() {
        SiteViewSetting.put("siteA", SiteViewSetting.LANDSCAPE);
        assertTrue(Prefers.getPrefers().contains(KEY));
        assertEquals(SiteViewSetting.LANDSCAPE, SiteViewSetting.get("siteA"));
        SiteViewSetting.put("siteA", SiteViewSetting.FOLLOW_SOURCE);
        assertEquals(SiteViewSetting.FOLLOW_SOURCE, SiteViewSetting.get("siteA"));
        assertFalse(Prefers.getPrefers().contains(KEY));
    }

    @Test
    public void onlyTheChangedSiteIsKept() {
        SiteViewSetting.put("siteA", SiteViewSetting.PORTRAIT);
        SiteViewSetting.put("siteB", SiteViewSetting.SQUARE);
        assertEquals(SiteViewSetting.PORTRAIT, SiteViewSetting.get("siteA"));
        assertEquals(SiteViewSetting.SQUARE, SiteViewSetting.get("siteB"));
        SiteViewSetting.put("siteA", SiteViewSetting.FOLLOW_SOURCE);
        assertEquals(SiteViewSetting.FOLLOW_SOURCE, SiteViewSetting.get("siteA"));
        assertEquals(SiteViewSetting.SQUARE, SiteViewSetting.get("siteB"));
        assertTrue(Prefers.getPrefers().contains(KEY));
    }

    @Test
    public void ratiosMatchTheSelectedShape() {
        SiteViewSetting.put("siteA", SiteViewSetting.PORTRAIT);
        assertEquals(Style.rect().getRatio(), SiteViewSetting.apply("siteA", Style.rect()).getRatio(), 0.0001f);
        SiteViewSetting.put("siteA", SiteViewSetting.LANDSCAPE);
        assertEquals(1.33f, SiteViewSetting.apply("siteA", Style.rect()).getRatio(), 0.0001f);
        SiteViewSetting.put("siteA", SiteViewSetting.SQUARE);
        assertEquals(1f, SiteViewSetting.apply("siteA", Style.rect()).getRatio(), 0.0001f);
    }

    @Test
    public void listAndOvalStylesAreNeverRewritten() {
        SiteViewSetting.put("siteA", SiteViewSetting.SQUARE);
        assertTrue(SiteViewSetting.apply("siteA", Style.list()).isList());
        assertTrue(SiteViewSetting.apply("siteA", new Style("oval", 1f)).isOval());
    }

    @Test
    public void staleFollowSourceValueFromDiskIsIgnored() {
        Prefers.put(KEY, "{\"siteA\":0,\"siteB\":2}");
        assertEquals(SiteViewSetting.FOLLOW_SOURCE, SiteViewSetting.get("siteA"));
        assertEquals(SiteViewSetting.LANDSCAPE, SiteViewSetting.get("siteB"));
    }
}
