# -*- coding: utf-8 -*-
"""
课程设计报告配图库（Pillow 实现，微软雅黑）。

提供 6 类开箱即用的图：用例图、分层架构图、功能结构图、类图、流程图、状态转换图。
每个 build_* 函数接收一份「纯数据 spec」，输出 PNG，便于各项目复用。

依赖：Pillow（本机 D:\\System\\Python314 已装）。
"""
import os
from PIL import Image, ImageDraw, ImageFont

FONT_REG = "C:/Windows/Fonts/msyh.ttc"
FONT_BOLD = "C:/Windows/Fonts/msyhbd.ttc"

# 主题色
C_LINE = "#33506B"
C_BOX_FILL = "#EAF2FB"
C_BOX_EDGE = "#3B6EA5"
C_ROOT_FILL = "#D6E6F7"
C_ACCENT = "#C0392B"
C_TEXT = "#16222E"
C_MUTED = "#5A6B7B"
C_BG = "#FFFFFF"


class Diagram:
    def __init__(self, width, height, bg=C_BG):
        self.w = width
        self.h = height
        self.img = Image.new("RGB", (width, height), bg)
        self.d = ImageDraw.Draw(self.img)
        self._fc = {}

    # ---------------- 字体
    def font(self, size, bold=False):
        key = (size, bold)
        if key not in self._fc:
            self._fc[key] = ImageFont.truetype(FONT_BOLD if bold else FONT_REG, size)
        return self._fc[key]

    # ---------------- 文本
    def text(self, x, y, s, size=14, bold=False, color=C_TEXT, anchor="la"):
        self.d.text((x, y), s, font=self.font(size, bold), fill=color, anchor=anchor)

    def _wrap(self, s, size, bold, maxw):
        f = self.font(size, bold)
        out = []
        for para in s.split("\n"):
            if maxw is None:
                out.append(para)
                continue
            cur = ""
            for ch in para:
                if self.d.textlength(cur + ch, font=f) <= maxw:
                    cur += ch
                else:
                    out.append(cur)
                    cur = ch
            out.append(cur)
        return out

    def text_center(self, cx, cy, s, size=14, bold=False, color=C_TEXT, maxw=None):
        lines = self._wrap(s, size, bold, maxw)
        f = self.font(size, bold)
        lh = size + 4
        total = lh * len(lines)
        y = cy - total / 2
        for ln in lines:
            self.d.text((cx, y), ln, font=f, fill=color, anchor="ma")
            y += lh

    # ---------------- 图元
    def box(self, x, y, w, h, s="", fill=C_BOX_FILL, edge=C_BOX_EDGE, size=14,
            bold=False, tc=C_TEXT, radius=8, width=2, maxw=None):
        self.d.rounded_rectangle([x, y, x + w, y + h], radius=radius, fill=fill,
                                 outline=edge, width=width)
        if s:
            self.text_center(x + w / 2, y + h / 2, s, size=size, bold=bold,
                             color=tc, maxw=maxw or (w - 16))

    def ellipse(self, x, y, w, h, s="", fill=C_BOX_FILL, edge=C_BOX_EDGE, size=14,
                bold=False, tc=C_TEXT, width=2):
        self.d.ellipse([x, y, x + w, y + h], fill=fill, outline=edge, width=width)
        if s:
            self.text_center(x + w / 2, y + h / 2, s, size=size, bold=bold, color=tc,
                             maxw=w * 0.72)

    def line(self, x1, y1, x2, y2, color=C_LINE, width=2):
        self.d.line([x1, y1, x2, y2], fill=color, width=width)

    def arrow(self, x1, y1, x2, y2, color=C_LINE, width=2, head=9, dashed=False):
        if dashed:
            self._dashed(x1, y1, x2, y2, color, width)
        else:
            self.line(x1, y1, x2, y2, color, width)
        import math
        ang = math.atan2(y2 - y1, x2 - x1)
        for da in (math.radians(24), -math.radians(24)):
            ax = x2 - head * math.cos(ang + da)
            ay = y2 - head * math.sin(ang + da)
            self.line(x2, y2, ax, ay, color, width)

    def _dashed(self, x1, y1, x2, y2, color, width, seg=8, gap=6):
        import math
        total = math.hypot(x2 - x1, y2 - y1)
        if total == 0:
            return
        ux, uy = (x2 - x1) / total, (y2 - y1) / total
        t = 0
        while t < total:
            e = min(t + seg, total)
            self.line(x1 + ux * t, y1 + uy * t, x1 + ux * e, y1 + uy * e, color, width)
            t = e + gap

    def title(self, s, size=22):
        self.text(self.w / 2, 26, s, size=size, bold=True, color=C_TEXT, anchor="ma")

    def save(self, path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        self.img.save(path)
        print("saved:", path)


def _grid_positions(n, cols, x0, y0, cw, ch, gx, gy):
    pos = []
    for i in range(n):
        r, c = divmod(i, cols)
        pos.append((x0 + c * (cw + gx), y0 + r * (ch + gy)))
    return pos


# ------------------------------------------------------------------ 用例图

def build_use_case(path, spec):
    """spec = {'title':..,'actors':[..],'cases':[..],'system':'系统名'}"""
    actors = spec["actors"]
    cases = spec["cases"]
    cols = min(3, max(1, len(cases)))
    rows = (len(cases) + cols - 1) // cols
    cw, ch, gx, gy = 280, 68, 34, 22
    sys_w = cols * cw + (cols - 1) * gx + 48
    sys_h = rows * ch + (rows - 1) * gy + 96
    actors_h = sum(1 for _ in actors) * 120 + 40
    W = 320 + sys_w + 260
    H = max(sys_h, actors_h) + 110
    d = Diagram(W, H)
    d.title(spec.get("title", "系统用例图"))

    top = 96
    # 系统边界
    sx, sy = 320, top - 20
    d.d.rounded_rectangle([sx, sy, sx + sys_w, sy + sys_h], radius=14,
                          outline=C_MUTED, width=2)
    d.text(sx + sys_w / 2, sy + 16, spec.get("system", "系统"), size=16, bold=True,
           color=C_MUTED, anchor="ma")

    case_xy = []
    for i, c in enumerate(cases):
        r, col = divmod(i, cols)
        x = sx + 24 + col * (cw + gx)
        y = sy + 48 + r * (ch + gy)
        d.ellipse(x, y, cw, ch, c, size=13, fill="#F2F7FC", edge=C_BOX_EDGE)
        case_xy.append((x + cw / 2, y + ch / 2, x, x + cw))

    # 参与者
    for i, a in enumerate(actors):
        y = top + 20 + i * ((H - top - 60) / max(1, len(actors)))
        d.box(40, y, 210, 66, a, size=15, bold=True, fill=C_ROOT_FILL)
        # 连线到所有用例
        for cx, cy, lx, rx in case_xy:
            d.line(250, y + 33, lx, cy, color="#9AAFBF", width=1)
    d.save(path)


# ------------------------------------------------------------------ 分层架构图

def build_architecture(path, spec):
    """spec={'title':..,'layers':[{'name':..,'color':..,'items':[...]}]}"""
    layers = spec["layers"]
    lh, gy = 96, 22
    W = 1080
    H = 110 + len(layers) * (lh + gy)
    d = Diagram(W, H)
    d.title(spec.get("title", "系统架构图"))
    y = 96
    palette = ["#D6E6F7", "#E3F0DA", "#FCEFD6", "#F3E1EC", "#E1E9F5", "#E8E4F3"]
    for i, ly in enumerate(layers):
        fill = ly.get("color", palette[i % len(palette)])
        d.box(48, y, W - 96, lh, "", fill=fill, edge=C_BOX_EDGE, width=2, radius=10)
        d.text(72, y + 14, ly["name"], size=15, bold=True, color=C_TEXT)
        items = ly.get("items", [])
        if items:
            iw = (W - 96 - 48 - 24 * (len(items) - 1)) / len(items)
            for j, it in enumerate(items):
                ix = 72 + j * (iw + 24)
                d.box(ix, y + 42, iw, 40, it, size=12, fill="#FFFFFF",
                      edge=C_MUTED, width=1, radius=6)
        if i < len(layers) - 1:
            d.arrow(W / 2, y + lh + 2, W / 2, y + lh + gy - 2, color=C_MUTED, head=8)
        y += lh + gy
    d.save(path)


# ------------------------------------------------------------------ 功能结构图

def build_function_tree(path, spec):
    """spec={'title':..,'root':'系统','groups':[{'name':..,'leaves':[...]}]}"""
    groups = spec["groups"]
    cols = len(groups)
    gw, gch, gy = 150, 46, 16
    W = max(1080, cols * (max(len(g["leaves"]) for g in groups) * (gw + 16) + 40))
    maxleaf = max(len(g["leaves"]) for g in groups)
    leaf_block_w = maxleaf * (gw + 16)
    W = max(1080, cols * (leaf_block_w + 30))
    H = 560
    d = Diagram(W, H)
    d.title(spec.get("title", "系统功能结构图"))

    # 根
    rootw = 260
    d.box(W / 2 - rootw / 2, 92, rootw, 60, spec.get("root", "系统"), size=18, bold=True,
          fill=C_ROOT_FILL)
    colw = W / cols
    for i, g in enumerate(groups):
        cx = colw * i + colw / 2
        d.line(W / 2, 152, W / 2, 182, color=C_LINE, width=2)
        d.line(colw * 0 + colw / 2 if cols > 1 else W / 2, 182, colw * (cols - 1) + colw / 2, 182,
               color=C_LINE, width=2)
        d.line(cx, 182, cx, 210, color=C_LINE, width=2)
        d.box(cx - colw * 0.38, 210, colw * 0.76, 52, g["name"], size=14, bold=True,
              fill="#DCEAF7")
        leaves = g["leaves"]
        n = len(leaves)
        for j, lf in enumerate(leaves):
            lw = min(180, (W / cols - 30))
            lx = cx - lw / 2
            ly = 300 + j * (gch + gy)
            d.line(cx, 262 if j == 0 else ly - gy - 2, cx, ly, color=C_LINE, width=1)
            d.box(lx, ly, lw, gch, lf, size=11, fill="#F5F9FD", edge=C_MUTED, width=1,
                  radius=6)
    d.save(path)


# ------------------------------------------------------------------ 类图

def build_class_diagram(path, spec):
    """spec={'title':..,'classes':[{'name':..,'stereo':..,'fields':[...],'methods':[...]}],
             'relations':[{'from':..,'to':..,'label':..}]}"""
    classes = spec["classes"]
    cols = min(4, max(1, len(classes)))
    rows = (len(classes) + cols - 1) // cols
    cw, gx, gy = 250, 60, 60
    W = max(1080, cols * (cw + gx) + 60)
    # 每个类高度按内容估算
    def ch_of(c):
        return 52 + 15 * (len(c.get("fields", [])) + len(c.get("methods", []))) + 16
    row_h = []
    for r in range(rows):
        hs = [ch_of(classes[r * cols + c]) for c in range(cols) if r * cols + c < len(classes)]
        row_h.append(max(hs) if hs else 120)
    H = 100 + sum(row_h) + gy * (rows - 1) + 60
    d = Diagram(W, H)
    d.title(spec.get("title", "系统类图"))

    centers = {}
    y = 92
    for r in range(rows):
        x = (W - (cols * cw + (cols - 1) * gx)) / 2
        for c in range(cols):
            idx = r * cols + c
            if idx >= len(classes):
                break
            cl = classes[idx]
            h = row_h[r]
            d.d.rounded_rectangle([x, y, x + cw, y + h], radius=8, fill="#FBFDFF",
                                  outline=C_BOX_EDGE, width=2)
            # 名称栏
            header = cl["name"]
            if cl.get("stereo"):
                header = "<<" + cl["stereo"] + ">>\n" + header
            d.d.rectangle([x, y, x + cw, y + 34], fill=C_ROOT_FILL)
            d.text_center(x + cw / 2, y + 17 if not cl.get("stereo") else y + 15,
                          header, size=13, bold=True, maxw=cw - 12)
            # 字段/方法
            ty = y + 42
            f = d.font(11)
            for fd in cl.get("fields", []):
                d.d.text((x + 10, ty), fd, font=f, fill=C_TEXT)
                ty += 15
            if cl.get("methods"):
                ty += 4
                d.line(x, ty - 4, x + cw, ty - 4, color="#C8D6E2", width=1)
                for mt in cl["methods"]:
                    d.d.text((x + 10, ty), mt, font=f, fill=C_MUTED)
                    ty += 15
            centers[cl["name"]] = (x + cw / 2, y + h / 2, x, y, cw, h)
            x += cw + gx
        y += row_h[r] + gy

    for rel in spec.get("relations", []):
        a, b = rel["from"], rel["to"]
        if a not in centers or b not in centers:
            continue
        ax, ay, axl, ayt, aw, ah = centers[a]
        bx, by, bxl, byt, bw, bh = centers[b]
        d.arrow(ax, ay, bx, by, color=C_ACCENT, width=2, head=9, dashed=True)
        if rel.get("label"):
            d.text((ax + bx) / 2, (ay + by) / 2 - 16, rel["label"], size=11,
                   color=C_ACCENT, anchor="ma")
    d.save(path)


# ------------------------------------------------------------------ 流程图

def build_flow(path, spec):
    """spec={'title':..,'nodes':[{'id':..,'text':..,'type':'start|end|proc|cond',
                                   'x':..,'y':..,'w':..}],
             'edges':[{'from':..,'to':..,'label':..}]}
       默认垂直主干布局；节点可给 x/y/w 显式定位（x 为左边、y 为顶边），
       分支节点放到右侧一列即可形成标准流程图分支。两遍法：先定位后绘制。"""
    nodes = spec["nodes"]
    bw, bh, gy = 340, 56, 44
    W = spec.get("width", 820)
    cx = 150
    y = 100
    pos = {}
    for n in nodes:
        t = n.get("type", "proc")
        nw = n.get("w", bw)
        nh = n.get("h", bh)
        if "x" in n and "y" in n:
            x0, y0 = n["x"], n["y"]
        else:
            x0, y0 = cx, y
            y += nh + gy
        draw_w = nw - 60 if t in ("start", "end") else nw
        pos[n["id"]] = {"l": x0, "t": y0, "r": x0 + draw_w, "b": y0 + nh,
                        "cx": x0 + nw / 2, "cy": y0 + nh / 2,
                        "type": t, "w": nw, "h": nh, "text": n["text"]}

    H = spec.get("height") or (max(p["b"] for p in pos.values()) + 60)
    d = Diagram(W, H)
    d.title(spec.get("title", "流程图"))

    for p in pos.values():
        t = p["type"]
        if t in ("start", "end"):
            d.box(p["l"], p["t"], p["r"] - p["l"], p["h"], p["text"], size=14,
                  bold=True, fill=C_ROOT_FILL, radius=p["h"] / 2)
        elif t == "cond":
            d.box(p["l"], p["t"], p["w"], p["h"], p["text"], size=13,
                  fill="#FCEFD6", edge=C_ACCENT, radius=8)
        else:
            d.box(p["l"], p["t"], p["w"], p["h"], p["text"], size=14)

    for e in spec.get("edges", []):
        a, b = e["from"], e["to"]
        if a not in pos or b not in pos:
            continue
        A, B = pos[a], pos[b]
        if abs(A["cx"] - B["cx"]) < 4:
            d.arrow(A["cx"], A["b"], B["cx"], B["t"], color=C_LINE, width=2, head=9)
            if e.get("label"):
                d.text(A["cx"] + 10, (A["b"] + B["t"]) / 2, e["label"], size=12,
                       color=C_ACCENT, anchor="lm")
        elif abs(A["cy"] - B["cy"]) < 10:
            if B["l"] > A["r"]:
                d.arrow(A["r"], A["cy"], B["l"], B["cy"], color=C_LINE, width=2, head=9)
            else:
                d.arrow(A["l"], A["cy"], B["r"], B["cy"], color=C_LINE, width=2, head=9)
            if e.get("label"):
                d.text((A["r"] + B["l"]) / 2, A["cy"] - 12, e["label"], size=12,
                       color=C_ACCENT, anchor="ma")
        else:
            midy = (A["b"] + B["t"]) / 2
            d.line(A["cx"], A["b"], A["cx"], midy, color=C_LINE, width=2)
            d.line(A["cx"], midy, B["cx"], midy, color=C_LINE, width=2)
            d.arrow(B["cx"], midy, B["cx"], B["t"], color=C_LINE, width=2, head=9)
            if e.get("label"):
                d.text((A["cx"] + B["cx"]) / 2, midy - 12, e["label"], size=12,
                       color=C_ACCENT, anchor="ma")
    d.save(path)


def build_state(path, spec):
    """spec={'title':..,'states':[..],'transitions':[(a,b,label)]}"""
    states = spec["states"]
    n = len(states)
    W = 1080
    sw, sh = 200, 76
    per_col = 3
    cols = (n + per_col - 1) // per_col
    d = Diagram(W, 130 + per_col * (sh + 70))
    d.title(spec.get("title", "状态转换图"))
    pos = {}
    gx = (W - 180 - cols * sw) / max(1, cols - 1) if cols > 1 else 0
    for i, s in enumerate(states):
        col, row = divmod(i, per_col)
        x = 90 + col * (sw + gx)
        y = 110 + row * (sh + 70)
        d.box(x, y, sw, sh, s, size=14, bold=True, fill=C_ROOT_FILL, radius=sh / 2)
        pos[s] = (x + sw / 2, y + sh / 2, x, y)
    for a, b, label in spec.get("transitions", []):
        if a not in pos or b not in pos:
            continue
        ax, ay, axl, ayt = pos[a]
        bx, by, bxl, byt = pos[b]
        d.arrow(axl + sw, ay, bxl, by, color=C_LINE, width=2, head=9)
        d.text((axl + sw + bxl) / 2, (ay + by) / 2 - 16, label or "", size=11,
               color=C_ACCENT, anchor="ma")
    d.save(path)
