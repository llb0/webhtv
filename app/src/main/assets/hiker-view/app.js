/*
 * 海阔视图的页面控制器。
 *
 * 职责边界：本文件只负责「把宿主给的一页数据摆上来、把点击交回去」，
 * 不解析规则、不拼地址、不判断这条该不该显示——那些都在 Java 侧的 HikerPageSession。
 *
 * 与宿主的协议（hikerHost 是 Java 注入的 JavascriptInterface）：
 *   hikerHost.invoke(requestId, method, payload)   异步调用，跑完回调 HikerView.onResult(id)
 *   hikerHost.take(requestId)                      同步取一段 Base64 结果，取完返回 "#end"
 *   hikerHost.action(name, arg)                    页面主动告知宿主（toast / external / exit）
 */
(function (global) {
    'use strict';

    var HOST = global.hikerHost;
    var pending = new Map();
    var seq = 0;
    var state = {title: '', kind: 'list', canBack: false, canPage: false, tv: false, busy: false};

    var page = document.getElementById('page');
    var sentinel = document.getElementById('sentinel');
    var titleEl = document.getElementById('title');
    var statusEl = document.getElementById('status');
    var toastEl = document.getElementById('toast');
    var toastTimer = 0;

    // ------------------------------------------------------------------ 与宿主通信

    function call(method, payload) {
        return new Promise(function (resolve, reject) {
            if (!HOST) {
                reject(new Error('宿主未就绪'));
                return;
            }
            var id = 'r' + (++seq);
            pending.set(id, resolve);
            try {
                HOST.invoke(id, method, payload ? JSON.stringify(payload) : '');
            } catch (e) {
                pending.delete(id);
                reject(e);
            }
        });
    }

    function pull(id) {
        var b64 = '';
        for (var guard = 0; guard < 100000; guard++) {
            var chunk = HOST.take(id);
            if (!chunk || chunk === '#end') break;
            b64 += chunk;
        }
        if (!b64) return null;
        var binary = atob(b64);
        var bytes = new Uint8Array(binary.length);
        for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
        return JSON.parse(new TextDecoder('utf-8').decode(bytes));
    }

    // ------------------------------------------------------------------ 交互反馈

    function toast(text) {
        if (!text) return;
        toastEl.textContent = text;
        toastEl.classList.add('show');
        clearTimeout(toastTimer);
        toastTimer = setTimeout(function () {
            toastEl.classList.remove('show');
        }, 2200);
    }

    function setBusy(busy, text) {
        state.busy = busy;
        statusEl.textContent = busy ? (text || '加载中…') : '';
    }

    function setTitle(text) {
        if (text === undefined || text === null) return;
        state.title = text;
        titleEl.textContent = text || '海阔视图';
        document.title = state.title || '海阔视图';
    }

    // ------------------------------------------------------------------ 渲染

    function renderState(result, append) {
        if (!result) return;
        if (result.error) {
            toast(result.error);
            return;
        }
        if (result.toast) {
            toast(result.toast);
            return;
        }
        if (result.external) {
            HOST && HOST.action('external', result.external);
            return;
        }
        if (result.playing || result.noop) return;
        if (result.back) {
            HOST && HOST.action('exit');
            return;
        }
        if (result.pics) {
            openGallery(result);
            return;
        }
        if (result.text) {
            openReader(result);
            return;
        }
        if (result.title !== undefined) setTitle(result.title);
        if (result.canBack !== undefined) state.canBack = !!result.canBack;
        if (result.canPage !== undefined) state.canPage = !!result.canPage;
        if (result.kind) state.kind = result.kind;

        var list = append ? (result.append || []) : (result.items || []);
        if (!append) page.innerHTML = '';
        if (list.length) {
            page.insertAdjacentHTML('beforeend', global.HikerRender.render(list, state.tv));
        }
        if (!append) {
            window.scrollTo(0, 0);
            if (state.tv) global.HikerFocus.focusFirst();
            if (!list.length) page.innerHTML = '<div class="loading">这一页没有内容</div>';
        }
        fillIfShort();
    }

    /** 一屏没铺满就直接续下一页：否则用户要先把内容滑到底才知道还有东西。 */
    function fillIfShort() {
        if (!state.canPage || state.busy) return;
        setTimeout(function () {
            if (!state.canPage || state.busy) return;
            if (document.body.scrollHeight <= window.innerHeight + 240) more();
        }, 80);
    }

    // ------------------------------------------------------------------ 动作

    function open() {
        setBusy(true, '正在加载页面…');
        call('open').then(function (result) {
            setBusy(false);
            renderState(result, false);
        }).catch(function (e) {
            setBusy(false);
            toast('页面加载失败：' + e.message);
        });
    }

    function more() {
        if (!state.canPage || state.busy) return;
        setBusy(true, '正在加载下一页…');
        call('more').then(function (result) {
            setBusy(false);
            renderState(result, true);
        }).catch(function () {
            setBusy(false);
        });
    }

    function refresh() {
        setBusy(true, '正在刷新…');
        call('refresh').then(function (result) {
            setBusy(false);
            renderState(result, false);
        }).catch(function () {
            setBusy(false);
        });
    }

    function click(index, value) {
        if (state.busy) return;
        setBusy(true, '正在打开…');
        call('click', {index: index, value: value || ''}).then(function (result) {
            setBusy(false);
            renderState(result, false);
        }).catch(function (e) {
            setBusy(false);
            toast('打开失败：' + e.message);
        });
    }

    function back() {
        if (!state.canBack) {
            HOST && HOST.action('exit');
            return;
        }
        setBusy(true, '返回中…');
        call('back').then(function (result) {
            setBusy(false);
            renderState(result, false);
        }).catch(function () {
            setBusy(false);
        });
    }

    // ------------------------------------------------------------------ 图集 / 正文浮层

    var overlay = document.getElementById('overlay');
    var gallery = document.getElementById('gallery');
    var reader = document.getElementById('reader');
    var gImg = document.getElementById('g-img');
    var gTitle = document.getElementById('g-title');
    var rTitle = document.getElementById('r-title');
    var rBody = document.getElementById('r-body');
    var gClose = document.getElementById('g-close');
    var rClose = document.getElementById('r-close');
    var pics = [];
    var picIndex = 0;
    var lastFocus = null;
    /** 打开图集的那一条在列表里的下标：最后一张继续下滑就是「下一集」（hiker 的多图模式行为）。 */
    var galleryIndex = -1;

    function showPic(step) {
        if (!pics.length) return;
        picIndex = Math.max(0, Math.min(pics.length - 1, picIndex + step));
        gImg.src = pics[picIndex];
        gTitle.textContent = '第 ' + (picIndex + 1) + ' / ' + pics.length + ' 张';
        // 预取前后各一张，翻图不要等
        [picIndex - 1, picIndex + 1].forEach(function (i) {
            if (i >= 0 && i < pics.length) {
                var img = new Image();
                img.src = pics[i];
            }
        });
    }

    function openGallery(result) {
        pics = (result.pics || []).filter(function (src) {
            return !!src;
        });
        if (!pics.length) {
            toast('这一页没有可用图片');
            return;
        }
        lastFocus = document.activeElement;
        overlay.classList.remove('hidden');
        gallery.classList.remove('hidden');
        reader.classList.add('hidden');
        picIndex = 0;
        galleryIndex = typeof result.index === 'number' ? result.index : -1;
        showPic(0);
        global.HikerFocus.trap = galleryKeys;
        try {
            gClose.focus({preventScroll: true});
        } catch (e) {
        }
    }

    function openReader(result) {
        lastFocus = document.activeElement;
        overlay.classList.remove('hidden');
        reader.classList.remove('hidden');
        gallery.classList.add('hidden');
        rTitle.textContent = result.name || '正文';
        // 正文本身是 html（规则里的 <img>/<p>/<font>），和 rich_text 一样直接进来渲染
        rBody.innerHTML = String(result.text || '');
        rBody.scrollTop = 0;
        global.HikerFocus.trap = readerKeys;
        try {
            rClose.focus({preventScroll: true});
        } catch (e) {
        }
    }

    function closeOverlay() {
        global.HikerFocus.trap = null;
        overlay.classList.add('hidden');
        gallery.classList.add('hidden');
        reader.classList.add('hidden');
        gImg.removeAttribute('src');
        rBody.innerHTML = '';
        pics = [];
        picIndex = 0;
        if (lastFocus && lastFocus.focus) {
            try {
                lastFocus.focus({preventScroll: true});
            } catch (e) {
            }
        }
        lastFocus = null;
    }

    function galleryKeys(key, event) {
        event.preventDefault();
        if (key === 'Left') showPic(-1);
        else if (key === 'Right') showPic(1);
        else if (key === 'Down') nextEpisode();
        else if (key === 'Up') showPic(-1);
        else if (key === 'Escape' || key === 'Backspace' || key === 'Enter') closeOverlay();
    }

    /**
     * 多图模式翻到最后一张再往下就是下一集：直接拿列表里的下一条重新取内容，
     * 还是图集就留在浮层里接着翻，变成播放就交回播放链路。
     */
    function nextEpisode() {
        if (picIndex < pics.length - 1) {
            showPic(1);
            return;
        }
        if (galleryIndex < 0) return;
        setBusy(true, '正在取下一集…');
        call('click', {index: galleryIndex + 1, value: ''}).then(function (result) {
            setBusy(false);
            if (result && result.pics && result.pics.length) {
                var keep = lastFocus;
                openGallery(result);
                lastFocus = keep;
                return;
            }
            closeOverlay();
            renderState(result, false);
        }).catch(function (e) {
            setBusy(false);
            toast('取下一集失败：' + e.message);
        });
    }

    function readerKeys(key, event) {
        event.preventDefault();
        var step = Math.max(160, rBody.clientHeight * 0.85);
        if (key === 'Down') rBody.scrollBy(0, step);
        else if (key === 'Up') rBody.scrollBy(0, -step);
        else if (key === 'Right') rBody.scrollBy(0, step);
        else if (key === 'Left') rBody.scrollBy(0, -step);
        else if (key === 'Escape' || key === 'Backspace') closeOverlay();
        else if (key === 'Enter') closeOverlay();
    }

    function bindOverlay() {
        gClose.addEventListener('click', closeOverlay);
        rClose.addEventListener('click', closeOverlay);
        var stage = gallery.querySelector('.stage');
        stage.addEventListener('click', function (event) {
            var nav = event.target.closest('.nav');
            if (nav) showPic(parseInt(nav.getAttribute('data-dir'), 10) || 1);
        });
        // 手机上左右滑
        var startX = 0;
        var startY = 0;
        stage.addEventListener('touchstart', function (event) {
            startX = event.touches[0].clientX;
            startY = event.touches[0].clientY;
        }, {passive: true});
        stage.addEventListener('touchend', function (event) {
            var dx = event.changedTouches[0].clientX - startX;
            var dy = event.changedTouches[0].clientY - startY;
            if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy)) showPic(dx < 0 ? 1 : -1);
            else if (dy < -64 && Math.abs(dy) > Math.abs(dx)) nextEpisode();
        }, {passive: true});
    }

    // ------------------------------------------------------------------ 事件绑定

    function submitInput(box) {
        var index = parseInt(box.getAttribute('data-i'), 10);
        var field = box.querySelector('[data-role="input"]');
        if (isNaN(index) || !field) return;
        click(index, field.value || '');
    }

    function bind() {
        document.getElementById('back').addEventListener('click', back);
        document.getElementById('refresh').addEventListener('click', refresh);

        page.addEventListener('click', function (event) {
            var box = event.target.closest ? event.target.closest('.inputbox') : null;
            if (box) {
                if (event.target.closest('.go')) submitInput(box);
                return;
            }
            var el = event.target.closest ? event.target.closest('[data-i]') : null;
            if (!el) return;
            click(parseInt(el.getAttribute('data-i'), 10), '');
        });

        page.addEventListener('input', function (event) {
            var field = event.target;
            if (!field || field.getAttribute('data-role') !== 'input') return;
            var box = field.closest('.inputbox');
            if (!box) return;
            submitChange(parseInt(box.getAttribute('data-i'), 10), field.value || '');
        });

        page.addEventListener('keydown', function (event) {
            var field = event.target;
            if (!field || field.getAttribute('data-role') !== 'input') return;
            if (event.key === 'Enter' && !event.shiftKey && field.tagName === 'INPUT') {
                event.preventDefault();
                var box = field.closest('.inputbox');
                if (box) submitInput(box);
            }
        });
    }

    var changeTimer = 0;
    function submitChange(index, value) {
        if (isNaN(index)) return;
        clearTimeout(changeTimer);
        changeTimer = setTimeout(function () {
            call('change', {index: index, value: value}).catch(function () {
            });
        }, 320);
    }

    // ------------------------------------------------------------------ 翻页触发

    function watchPaging() {
        if (typeof IntersectionObserver === 'function') {
            var observer = new IntersectionObserver(function (entries) {
                for (var i = 0; i < entries.length; i++) {
                    if (entries[i].isIntersecting) more();
                }
            }, {rootMargin: '400px 0px'});
            observer.observe(sentinel);
        }
        global.addEventListener('scroll', function () {
            if (!state.canPage) return;
            var remain = document.body.scrollHeight - window.scrollY - window.innerHeight;
            if (remain < 600) more();
        }, {passive: true});
    }

    // ------------------------------------------------------------------ 启动

    global.HikerView = {
        start: function (opts) {
            opts = opts || {};
            state.tv = !!opts.tv;
            document.documentElement.classList.toggle('tv-mode', state.tv);
            if (state.tv) {
                // 电视上输入框默认只读，按确定才进入编辑
                document.addEventListener('focusin', function (event) {
                    var el = event.target;
                    if (el && el.tagName === 'INPUT' && !el.dataset.editing) el.readOnly = true;
                });
            }
            global.HikerFocus.install();
            global.HikerFocus.onReachEnd = function () {
                more();
            };
            global.HikerFocus.onBack = back;
            bind();
            bindOverlay();
            watchPaging();
            open();
        },

        onResult: function (id) {
            var result = pull(id);
            var resolve = pending.get(id);
            if (resolve) {
                pending.delete(id);
                resolve(result);
                return;
            }
            // 宿主主动推来的状态（本页内回退后的整页重绘）
            renderState(result, false);
        }
    };
})(window);
