/*
 * 遥控焦点导航。
 *
 * 页面本身是普通 HTML，电视上没有鼠标也没有 Tab 键，全靠方向键：这里在 document 上劫持
 * keydown，按几何位置找「那个方向上下一个可聚焦元素」，找不到才让浏览器自己滚一屏。
 *
 * 做法对齐 webhome / nostr.html 那套成熟实现：
 *   - keydown 统一规范化（keyCode 优先，key 兜底），方向/确定/返回/退格全覆盖；
 *   - 候选按「主轴距离 + 交叉轴偏移」打分，主轴 1.25、交叉轴 1.9，取最小；
 *   - 焦点移动后只在必要时 scrollIntoView，且留出上下安全边距，不抖屏；
 *   - 电视上输入框先 readonly（方向键不进输入态），按确定才进入编辑，
 *     Escape/返回 退出编辑——否则遥控一碰输入框就卡死。
 */
(function (global) {
    'use strict';

    var KEY_ALIAS = {
        37: 'Left', 38: 'Up', 39: 'Right', 40: 'Down',
        13: 'Enter', 23: 'Enter', 66: 'Enter',
        4: 'Escape', 27: 'Escape', 10009: 'Escape', 461: 'Escape',
        8: 'Backspace'
    };

    var KEY_TEXT = {
        ArrowLeft: 'Left', ArrowUp: 'Up', ArrowRight: 'Right', ArrowDown: 'Down',
        Enter: 'Enter', ' ': 'Enter', Escape: 'Escape', Esc: 'Escape',
        GoBack: 'Escape', BrowserBack: 'Escape', Backspace: 'Backspace'
    };

    var api = {
        onReachEnd: null,
        onBack: null,
        /**
         * 接管所有按键：图集/正文这类全屏浮层打开时，方向键是「翻图 / 翻页」而不是移焦点，
         * 浮层自己设这里，关掉时置回 null。
         */
        trap: null
    };

    var lastKey = '';
    var lastAt = 0;

    function normalize(event) {
        var byCode = KEY_ALIAS[event.keyCode];
        if (byCode) return byCode;
        var byKey = KEY_TEXT[event.key];
        return byKey || '';
    }

    function isTv() {
        return document.documentElement.classList.contains('tv-mode');
    }

    function isShown(el) {
        if (!el || el.disabled) return false;
        if (el.tabIndex < 0) return false;
        if (el.getAttribute('aria-hidden') === 'true') return false;
        // 「请选择」这类浮层打开时，背后的条目不该还能被遥控选中。
        var cover = document.getElementById('picker');
        if (cover && !cover.classList.contains('hidden') && !cover.contains(el)) return false;
        var style = window.getComputedStyle(el);
        if (!style || style.visibility === 'hidden' || style.display === 'none') return false;
        if (style.pointerEvents === 'none' && el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA') return false;
        var rect = el.getBoundingClientRect();
        return rect.width > 1 && rect.height > 1;
    }

    function focusables() {
        var nodes = document.querySelectorAll('.focusable, button, input, textarea');
        var out = [];
        for (var i = 0; i < nodes.length; i++) if (isShown(nodes[i])) out.push(nodes[i]);
        return out;
    }

    function center(rect) {
        return {x: rect.left + rect.width / 2, y: rect.top + rect.height / 2};
    }

    function current() {
        var active = document.activeElement;
        if (active && active !== document.body && isShown(active)) return active;
        return null;
    }

    function isEditable(el) {
        if (!el) return false;
        if (el.tagName === 'TEXTAREA') return !el.readOnly;
        return el.tagName === 'INPUT' && !el.readOnly;
    }

    /** 主轴距离 + 交叉轴偏移打分；主轴为负（目标在当前元素反方向）直接淘汰。 */
    function score(from, to, dir) {
        var a = from.getBoundingClientRect();
        var b = to.getBoundingClientRect();
        var ac = center(a);
        var bc = center(b);
        var main, cross;
        if (dir === 'Right') {
            main = b.left - a.right;
            cross = Math.abs(ac.y - bc.y);
            if (bc.x <= ac.x) return -1;
        } else if (dir === 'Left') {
            main = a.left - b.right;
            cross = Math.abs(ac.y - bc.y);
            if (bc.x >= ac.x) return -1;
        } else if (dir === 'Down') {
            main = b.top - a.bottom;
            cross = Math.abs(ac.x - bc.x);
            if (bc.y <= ac.y) return -1;
        } else {
            main = a.top - b.bottom;
            cross = Math.abs(ac.x - bc.x);
            if (bc.y >= ac.y) return -1;
        }
        if (main < -4) main = 0;
        return main * 1.25 + cross * 1.9;
    }

    function nearest(from, dir) {
        var list = focusables();
        var best = null;
        var bestScore = Infinity;
        for (var i = 0; i < list.length; i++) {
            var candidate = list[i];
            if (candidate === from) continue;
            var s = score(from, candidate, dir);
            if (s >= 0 && s < bestScore) {
                bestScore = s;
                best = candidate;
            }
        }
        return best;
    }

    function reveal(el) {
        var rect = el.getBoundingClientRect();
        var marginTop = 64;
        var marginBottom = 64;
        var viewH = window.innerHeight;
        var viewW = window.innerWidth;
        var needY = rect.top < marginTop || rect.bottom > viewH - marginBottom;
        var needX = rect.left < 8 || rect.right > viewW - 8;
        if (!needY && !needX) return;
        try {
            el.scrollIntoView({block: 'nearest', inline: 'nearest'});
        } catch (e) {
            el.scrollIntoView(false);
        }
    }

    function focusTo(el) {
        if (!el) return false;
        try {
            el.focus({preventScroll: true});
        } catch (e) {
            el.focus();
        }
        reveal(el);
        if (typeof api.onReachEnd === 'function' && nearEnd(el)) api.onReachEnd();
        return true;
    }

    /** 焦点落到最后一屏时就提前拉下一页，电视上没有「滚到底」这个动作。 */
    function nearEnd(el) {
        var list = focusables();
        if (!list.length) return false;
        var index = list.indexOf(el);
        return index >= list.length - 3;
    }

    function activate(el) {
        if (!el) return;
        if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
            if (isTv()) {
                el.readOnly = false;
                el.focus();
            }
            return;
        }
        el.click();
    }

    function move(dir) {
        var from = current();
        if (!from) {
            var list = focusables();
            if (list.length) focusTo(list[0]);
            return;
        }
        var next = nearest(from, dir);
        if (next) {
            focusTo(next);
            return;
        }
        // 这个方向上没有可聚焦元素：交还给页面滚动一屏，避免「按了没反应」。
        var step = Math.max(120, window.innerHeight * 0.6);
        if (dir === 'Up') window.scrollBy(0, -step);
        else if (dir === 'Down') window.scrollBy(0, step);
        else if (dir === 'Left') window.scrollBy(-step, 0);
        else window.scrollBy(step, 0);
    }

    function onKeyDown(event) {
        var key = normalize(event);
        if (!key) return;

        if (typeof api.trap === 'function') {
            api.trap(key, event);
            return;
        }

        var active = document.activeElement;
        var editing = isEditable(active);

        // 正在输入：只接返回键（退出编辑），其余键交给输入框
        if (editing) {
            if (key === 'Escape' || key === 'Backspace') {
                event.preventDefault();
                if (active.tagName === 'INPUT') active.readOnly = true;
                active.blur();
            }
            return;
        }

        if (key === 'Left' || key === 'Right' || key === 'Up' || key === 'Down') {
            event.preventDefault();
            if (isTv()) {
                // 遥控连按会一次跳好几个，压一下频率
                var now = Date.now();
                var gap = key === lastKey ? 56 : 38;
                if (now - lastAt < gap) return;
                lastAt = now;
                lastKey = key;
            }
            move(key);
            return;
        }

        if (key === 'Enter') {
            event.preventDefault();
            activate(current());
            return;
        }

        if (key === 'Escape' || key === 'Backspace') {
            event.preventDefault();
            if (typeof api.onBack === 'function') api.onBack();
        }
    }

    api.install = function () {
        document.addEventListener('keydown', onKeyDown, true);
    };

    /** 电视上进入页面先落在内容第一条，不要先停在顶栏的返回/刷新上。 */
    api.focusFirst = function () {
        var list = focusables();
        if (!list.length) return;
        var content = list.filter(function (el) {
            return el.closest && el.closest('#page');
        });
        focusTo(content.length ? content[0] : list[0]);
    };

    /** 按条目下标注入焦点：整页重绘后 DOM 全换了，得把焦点放回用户刚才那一条。 */
    api.focusByIndex = function (index) {
        if (index === undefined || index === null || index < 0) return false;
        var nodes = document.querySelectorAll('[data-i="' + index + '"]');
        for (var i = 0; i < nodes.length; i++) {
            if (isShown(nodes[i])) return focusTo(nodes[i]);
        }
        return false;
    };

    api.focusables = focusables;
    api.current = current;
    api.reveal = reveal;
    api.focusTo = focusTo;

    global.HikerFocus = api;
})(window);
