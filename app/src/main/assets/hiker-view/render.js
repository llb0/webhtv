/*
 * col_type 渲染层。
 *
 * 一张表定「一行几列、左右留白多少」（照 ArticleColTypeEnum / help_col_type.json），
 * 一个分组器把需要连续 push 聚合的类型（scroll_button / flex_button / card_pic_2_2）攒成一块，
 * 其余按格位顺序流式铺开——和海阔 RecyclerView(GridLayoutManager spanCount=12) 的打包规则一致。
 *
 * 这里只认 col_type，不做「这条是不是海报、是不是按钮」的判断：规则写什么就画什么。
 */
(function (global) {
    'use strict';

    /** 列数表：值 = 一行几列。 */
    var COLS = {
        movie_3: 3, movie_3_marquee: 3, movie_2: 2, movie_1: 1,
        movie_1_left_pic: 1, movie_1_vertical_pic: 1, movie_1_vertical_pic_blur: 1,
        text_1: 1, text_center_1: 1, text_2: 2, text_3: 3, text_4: 4, text_5: 5,
        long_text: 1, rich_text: 1,
        pic_3: 3, pic_3_square: 1, pic_2: 2, pic_2_card: 2,
        pic_1: 1, pic_1_full: 1, pic_1_center: 1, pic_1_card: 1,
        icon_4: 4, icon_4_card: 4, icon_small_4: 4, icon_small_3: 3,
        icon_3_round_fill: 3, icon_3_fill: 3, icon_round_4: 4, icon_round_small_4: 4,
        icon_2: 2, icon_2_round: 2,
        line: 1, line_blank: 1, avatar: 1, text_icon: 1,
        blank_block: 1, big_blank_block: 1, header: 1, footer: 1,
        x5_webview_single: 1, input: 1, icon_1_search: 1,
        card_pic_1: 1, card_pic_2: 2, card_pic_3: 3, card_pic_3_center: 3,
        card_pic_2_2: 2, card_pic_2_2_left: 2
    };

    /** 左右留白（ArticleColTypeEnum 的 leftRight）。 */
    var PAD = {
        3: 'pad-3', 4: 'pad-4', 6: 'pad-6', 10: 'pad-10', 12: 'pad-12', 2: 'pad-2', 0: 'pad-0'
    };

    var PAD_OF = {
        movie_3: 4, movie_3_marquee: 4, movie_2: 6, movie_1: 12,
        movie_1_left_pic: 12, movie_1_vertical_pic: 12, movie_1_vertical_pic_blur: 12,
        text_1: 12, text_center_1: 12, text_2: 10, text_3: 10, text_4: 10, text_5: 10,
        long_text: 12, rich_text: 12,
        pic_3: 4, pic_3_square: 4, pic_2: 6, pic_2_card: 6, pic_1: 12, pic_1_full: 12,
        pic_1_center: 12, pic_1_card: 12,
        icon_4: 3, icon_4_card: 3, icon_small_4: 3, icon_small_3: 4,
        icon_3_round_fill: 4, icon_3_fill: 4, icon_round_4: 3, icon_round_small_4: 3,
        icon_2: 6, icon_2_round: 6,
        card_pic_1: 12, card_pic_2: 6, card_pic_2_2: 6, card_pic_2_2_left: 6,
        card_pic_3: 4, card_pic_3_center: 4,
        avatar: 12, text_icon: 12, header: 12, footer: 12
    };

    function esc(text) {
        return String(text == null ? '' : text)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    /** 海阔的文本着色约定：“红色” ‘橙色’。 */
    function colorize(text) {
        var out = esc(text);
        out = out.replace(/“([^”]{0,80})”/g, '<span class="c-red">$1</span>');
        out = out.replace(/‘([^’]{0,80})’/g, '<span class="c-orange">$1</span>');
        return out;
    }

    function extraOf(item) {
        var raw = item && item.extra;
        if (!raw) return {};
        if (typeof raw === 'object') return raw;
        try {
            var parsed = JSON.parse(raw);
            return parsed && typeof parsed === 'object' ? parsed : {};
        } catch (e) {
            return {};
        }
    }

    function isOnChip(item) {
        var url = (item && item.url) || '';
        var extra = extraOf(item);
        if (extra.selected === true || extra.on === true) return true;
        return url.indexOf('hiker://empty') === 0;
    }

    function typeOf(item) {
        var t = item && item.type ? String(item.type).trim() : '';
        return t || 'text_1';
    }

    function imageOf(item) {
        return (item && (item.pic || item.img || (/(\.jpg|\.jpeg|\.png|\.webp|\.gif)(\?|#|$)/i.test(item.url || '') ? item.url : ''))) || '';
    }

    function openAttr(index) {
        return ' data-i="' + index + '" tabindex="0" role="button"';
    }

    function wrap(inner, cls, span, pad, index, extraStyle) {
        var style = '--span:' + span + ';' + (extraStyle || '');
        var clickable = index === undefined || index === null ? '' : openAttr(index);
        var focus = index === undefined || index === null ? '' : ' focusable';
        return '<div class="item ' + (cls || '') + ' ' + (PAD[pad] || '') + focus + '" style="' + style + '"' + clickable + '>' + inner + '</div>';
    }

    function pic(url, shape, alt) {
        if (!url) return '<div class="pic ' + shape + '"></div>';
        return '<div class="pic ' + shape + '"><img loading="lazy" referrerpolicy="no-referrer" src="' + esc(url) + '" alt="' + esc(alt || '') + '"></div>';
    }

    function titleOf(item) {
        return item && item.title ? String(item.title) : '';
    }

    // ------------------------------------------------------------------ 单条渲染

    function renderOne(item, index, tv) {
        var t = typeOf(item);
        var cols = COLS[t] || 1;
        var span = Math.round(60 / cols);
        var pad = PAD_OF[t] === undefined ? 6 : PAD_OF[t];
        var title = titleOf(item);
        var desc = item && item.desc ? String(item.desc) : '';
        var url = (item && item.url) || '';
        var extra = extraOf(item);
        var img = imageOf(item);

        switch (t) {

            // ---------------------------------------------------------- 影视卡片

            case 'movie_3':
            case 'movie_2':
                return wrap('<div class="card">' + pic(img, 'poster round') +
                    '<div class="name">' + colorize(title) + '</div>' +
                    (desc ? '<div class="desc">' + colorize(desc) + '</div>' : '') + '</div>',
                    'movie', span, pad, index);

            case 'movie_3_marquee':
                return wrap('<div class="card marquee">' + pic(img, 'poster round') +
                    '<div class="name"><span>' + colorize(title) + '</span></div>' +
                    (desc ? '<div class="desc">' + colorize(desc) + '</div>' : '') + '</div>',
                    'movie', span, pad, index);

            case 'movie_1':
                return wrap('<div class="card one">' + pic(img, 'wide round') +
                    (title ? '<div class="name">' + colorize(title) + '</div>' : '') +
                    (desc ? '<div class="desc">' + colorize(desc) + '</div>' : '') + '</div>' +
                    (extra.lineVisible === false ? '' : '<div class="hr"></div>'),
                    'movie', span, pad, index);

            case 'movie_1_left_pic':
                return wrap('<div class="card one">' +
                    '<div class="row"><div class="thumb">' + pic(img, 'square round') + '</div>' +
                    '<div class="body">' + (title ? '<div class="name">' + colorize(title) + '</div>' : '') +
                    (desc ? '<div class="desc">' + colorize(desc) + '</div>' : '') + '</div></div>' +
                    (extra.lineVisible === false ? '' : '<div class="hr"></div>') + '</div>',
                    'movie', span, pad, index);

            case 'movie_1_vertical_pic':
                return wrap('<div class="card one">' +
                    '<div class="row"><div class="thumb vert">' + pic(img, 'poster round') + '</div>' +
                    '<div class="body">' + (title ? '<div class="name">' + colorize(title) + '</div>' : '') +
                    (desc ? '<div class="desc">' + colorize(desc) + '</div>' : '') + '</div></div>' +
                    (extra.lineVisible === false ? '' : '<div class="hr"></div>') + '</div>',
                    'movie', span, pad, index);

            case 'movie_1_vertical_pic_blur':
                return wrap('<div class="blurwrap' + (extra.gradient ? ' gradient' : '') + '">' +
                    '<div class="bg" style="background-image:url(\'' + esc(img).replace(/'/g, '%27') + '\')"></div>' +
                    '<div class="fg row"><div class="thumb vert">' + pic(img, 'poster round') + '</div>' +
                    '<div class="body">' + (title ? '<div class="name">' + colorize(title) + '</div>' : '') +
                    (desc ? '<div class="desc">' + colorize(desc) + '</div>' : '') + '</div></div></div>',
                    'movie', span, pad, index);

            // ---------------------------------------------------------- 文本

            case 'text_1':
            case 'text_2':
            case 'text_3':
            case 'text_4':
            case 'text_5':
                return wrap('<div class="txt' + (extra.textAlign === 'left' ? ' left' : '') + '"' +
                    sizeStyle(extra) + '>' + colorize(title) + '</div>',
                    'text', span, pad, index);

            case 'text_center_1':
                return wrap('<div class="txt center"' + sizeStyle(extra) + '>' + colorize(title) + '</div>',
                    'text', span, pad, index);

            case 'long_text':
                return wrap('<div class="txt long"' + sizeStyle(extra) + '>' + colorize(title) + '</div>',
                    'text', span, pad, index);

            case 'rich_text':
                return wrap('<div class="rich"' + richStyle(extra) + '>' + richHtml(title) + '</div>',
                    'rich', span, pad, index);

            // ---------------------------------------------------------- 图片

            case 'pic_3':
                return wrap(pic(img, 'poster round'), 'picitem', span, pad, index);

            case 'pic_3_square':
                return wrap(pic(img, 'square round'), 'picitem', span, pad, index);

            case 'pic_2':
                return wrap(pic(img, 'poster round'), 'picitem', span, pad, index);

            case 'pic_2_card':
                return wrap(pic(img, 'vertical round'), 'picitem', span, pad, index);

            case 'pic_1':
                return wrap(pic(img, 'wide round'), 'picitem', span, pad, index);

            case 'pic_1_full':
                return wrap(pic(img, 'natural'), 'picitem', span, pad, index);

            case 'pic_1_center':
                return wrap('<div style="display:flex;justify-content:center">' +
                    '<div style="max-width:100%;max-height:45vh">' + pic(img, 'natural') + '</div></div>',
                    'picitem', span, pad, index);

            case 'pic_1_card':
                return wrap('<div class="card">' + pic(img, 'wide round') +
                    (title ? '<div class="name">' + colorize(title) + '</div>' : '') + '</div>',
                    'picitem', span, pad, index);

            // ---------------------------------------------------------- 图标格

            case 'icon_4':
            case 'icon_4_card':
            case 'icon_small_4':
            case 'icon_round_4':
            case 'icon_round_small_4':
            case 'icon_3_round_fill':
            case 'icon_3_fill':
            case 'icon_small_3': {
                var small = t.indexOf('small') >= 0;
                var circle = t.indexOf('round') >= 0;
                return wrap('<div class="iconcell' + (small ? ' small' : '') + '">' +
                    pic(img, circle ? 'circle' : 'square round') +
                    '<div class="label">' + colorize(title) + '</div></div>',
                    'iconitem', span, pad, index);
            }

            case 'icon_2':
            case 'icon_2_round':
                return wrap('<div class="iconrow">' + pic(img, t === 'icon_2_round' ? 'circle' : 'square round') +
                    '<div class="label">' + colorize(title) + '</div></div>',
                    'iconitem', span, pad, index);

            // ---------------------------------------------------------- 杂项

            case 'line':
                return wrap('<div class="hr"></div>', 'lineitem', 60, 12);

            case 'line_blank':
                return wrap('<div class="hr blank"></div>', 'lineitem', 60, 12);

            case 'blank_block':
                return wrap('<div class="gap"></div>', 'lineitem', 60, 0);

            case 'big_blank_block':
                return wrap('<div class="gap big"></div>', 'lineitem', 60, 0);

            case 'header':
            case 'footer':
                return wrap('<div class="txt center">' + colorize(title) + '</div>', 'text', 60, 12, index);

            case 'avatar':
                return wrap('<div class="avatar">' + pic(img, 'circle') +
                    '<div class="name">' + colorize(title) + '</div>' +
                    (desc ? '<div class="extra">' + desc + '</div>' : '') + '</div>',
                    'avataritem', 60, 12, index);

            case 'text_icon':
                return wrap('<div class="texticon"><div>' + colorize(title) + '</div>' +
                    (img ? '<div class="pic"><img src="' + esc(img) + '" alt=""></div>' : '<div class="arrow"></div>') +
                    '</div>', 'texticonitem', 60, 12, index);

            // ---------------------------------------------------------- 网页块

            case 'x5_webview_single':
                return wrap(x5(item, url), 'x5item', 60, 12);

            // ---------------------------------------------------------- 输入

            case 'input':
                // 输入框整体不是一个可点条目：data-i 挂在 .inputbox 上，由里面的按钮/回车触发
                return wrap(inputBox(item, index, extra, title, tv), 'inputitem', 60, 12);

            case 'icon_1_search':
                return wrap('<div class="searchbar"><div class="lens"></div><div>' +
                    esc(title || '搜索') + '</div></div>', 'searchitem', 60, 12, index);

            default:
                // 未知 col_type：按一行一列的文本兜底，绝不丢条目——丢了就是用户眼里的「内容没了」。
                return wrap('<div class="txt">' + colorize(title || desc) + '</div>', 'text', 60, 12, index);
        }
    }

    function sizeStyle(extra) {
        var size = parseFloat(extra && extra.textSize);
        return size > 0 ? ' style="font-size:' + size + 'px"' : '';
    }

    function richStyle(extra) {
        var style = [];
        var size = parseFloat(extra && extra.textSize);
        if (size > 0) style.push('font-size:' + size + 'px');
        var spacing = parseFloat(extra && extra.lineSpacing);
        if (spacing > 0) style.push('line-height:' + (16 + spacing) + 'px');
        return style.length ? ' style="' + style.join(';') + '"' : '';
    }

    /** #originalSize# 只是「按原尺寸、别横向拉满」的标记，剥掉标记、让 CSS 放宽约束即可。 */
    function richHtml(html) {
        return String(html || '')
            .replace(/(<img[^>]*src=["'])([^"']*?)#originalSize#(["'])/gi, '$1$2$3');
    }

    function x5(item, url) {
        var desc = String((item && item.desc) || '');
        var height = '240px';
        var screenMinus = /screen\s*-\s*(\d+)/i.exec(desc);
        if (screenMinus) height = 'calc(100vh - ' + screenMinus[1] + 'px)';
        else if (/screen/i.test(desc)) height = '100vh';
        else if (/video/i.test(desc)) height = '56.25vw';
        else if (/auto/i.test(desc)) height = '70vh';
        else {
            var px = /(\d{2,4})/.exec(desc);
            if (px) height = px[1] + 'px';
        }
        if (!/^https?:/i.test(url)) {
            return '<div class="card"><div class="name">' + colorize((item && item.title) || '网页块') + '</div>' +
                '<div class="desc">该网页块没有可直接打开的地址</div></div>';
        }
        return '<iframe class="x5" src="' + esc(url) + '" style="height:' + height + '" ' +
            'referrerpolicy="no-referrer" sandbox="allow-scripts allow-same-origin allow-forms allow-popups"></iframe>';
    }

    function inputBox(item, index, extra, title, tv) {
        var type = extra.type || 'text';
        var value = esc(extra.defaultValue || '');
        var goText = extra.titleVisible === false ? '' : esc(title || '确定');
        var go = goText ? '<div class="go focusable" tabindex="0" role="button">' + goText + '</div>' : '';
        // 电视上方向键不该掉进输入框：先 readonly，按确定才进入编辑（webhome 的成熟做法）。
        var lock = tv ? ' readonly' : '';
        if (type === 'textarea') {
            var rows = parseInt(extra.height, 10);
            var h = rows > 0 ? (rows * 36) + 'px' : '96px';
            return '<div class="inputbox multi" data-i="' + index + '">' +
                '<textarea data-role="input" style="height:' + h + '"' + lock +
                ' placeholder="' + esc(extra.hint || '') + '">' + value + '</textarea>' + go + '</div>';
        }
        var inputType = type === 'password' ? 'password' : (type === 'number' ? 'number' : 'text');
        return '<div class="inputbox" data-i="' + index + '">' +
            '<input data-role="input" type="' + inputType + '"' + lock + ' value="' + value + '"' +
            ' placeholder="' + esc(extra.hint || '') + '">' + go + '</div>';
    }

    // ------------------------------------------------------------------ 分组与整页

    /** 需要连续 push 聚合的类型：chip 行、上下双卡。 */
    function isGrouped(type) {
        return type === 'scroll_button' || type === 'flex_button' ||
            type === 'card_pic_2_2' || type === 'card_pic_2_2_left';
    }

    function renderChips(items, kind) {
        var html = items.map(function (item, i) {
            var extra = extraOf(item);
            var on = isOnChip(item);
            var size = parseFloat(extra.textSize);
            var style = size > 0 ? ' style="font-size:' + size + 'px"' : '';
            if (extra.backgroundColor) style = ' style="background:' + esc(extra.backgroundColor) + (size > 0 ? ';font-size:' + size + 'px' : '') + '"';
            return '<div class="chip focusable' + (on ? ' on' : '') + '"' + style +
                ' tabindex="0" role="button" data-i="' + item.__i + '">' + colorize(item.title || '') + '</div>';
        }).join('');
        return '<div class="item chips' + (kind === 'scroll_button' ? ' scroll' : '') + '" style="--span:60">' + html + '</div>';
    }

    function renderStack(items, left) {
        var inner = items.map(function (item) {
            return cardPic(item, true);
        }).join('');
        return '<div class="item' + (left ? ' cardstack-left' : '') + '" style="--span:30">' +
            '<div class="stack">' + inner + '</div></div>';
    }

    function cardPic(item, inStack) {
        var desc = String(item.desc || '').trim();
        var blur = desc === '' ? 15 : parseInt(desc, 10);
        if (isNaN(blur)) blur = 15;
        blur = Math.max(0, Math.min(25, blur));
        var img = imageOf(item);
        var title = item.title || '';
        return '<div class="cardpic focusable" tabindex="0" role="button" data-i="' + item.__i + '">' +
            '<div class="bg" style="background-image:url(\'' + esc(img).replace(/'/g, '%27') + '\');filter:blur(' + (blur / 3).toFixed(1) + 'px)"></div>' +
            (blur > 0 ? '<div class="veil"></div>' : '') +
            (title ? '<div class="cap">' + colorize(title) + '</div>' : '') + '</div>';
    }

    function renderCardPicOne(item) {
        var span = typeOf(item) === 'card_pic_1' ? 60 : 30;
        return '<div class="item" style="--span:' + span + ';padding:4px 6px">' + cardPic(item) + '</div>';
    }

    /**
     * 整页渲染：按海阔的流式规则打包成块。
     * @param items  条目数组（每条的 __i 是它在规则结果里的下标，点击要用）
     * @param tv     电视模式
     * @returns {string} HTML
     */
    function render(items, tv) {
        var out = [];
        for (var i = 0; i < items.length; i++) {
            var item = items[i];
            // 下标以宿主给的 index 为准：翻页时 append 回来的条目在原页里的位置不是这里的 i，
            // 用 i 去点会点到别的条目上。
            if (item.__i === undefined) item.__i = typeof item.index === 'number' ? item.index : i;
            var type = typeOf(item);

            if (type === 'scroll_button' || type === 'flex_button') {
                var chips = [];
                while (i < items.length && typeOf(items[i]) === type) {
                    if (items[i].__i === undefined) items[i].__i = typeof items[i].index === 'number' ? items[i].index : i;
                    chips.push(items[i]);
                    i++;
                }
                i--;
                out.push(renderChips(chips, type));
                continue;
            }

            if (type === 'card_pic_2_2' || type === 'card_pic_2_2_left') {
                var pair = [];
                while (i < items.length && typeOf(items[i]) === type && pair.length < 2) {
                    if (items[i].__i === undefined) items[i].__i = typeof items[i].index === 'number' ? items[i].index : i;
                    pair.push(items[i]);
                    i++;
                }
                i--;
                out.push(renderStack(pair, type === 'card_pic_2_2_left'));
                continue;
            }

            if (type === 'card_pic_1' || type === 'card_pic_2' || type === 'card_pic_3' || type === 'card_pic_3_center') {
                out.push(renderCardPicOne(item));
                continue;
            }

            out.push(renderOne(item, item.__i, tv));
        }
        return out.join('');
    }

    global.HikerRender = {
        render: render,
        typeOf: typeOf,
        esc: esc,
        colorize: colorize,
        extraOf: extraOf
    };
})(window);
