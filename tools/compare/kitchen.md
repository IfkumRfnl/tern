# Heading one

A paragraph with **bold**, *italic*, ***both***, ~~struck~~, `inline code`, a [link](https://example.com/docs), a bare https://example.com/a/b?c=1 and an <https://example.com> one. Then `src/tide.ts:12`, [tide.ts](src/tide.ts), a commit 3d592c3f6405 and #1234.
A line right under it, with no blank line between.  
And one after a hard break.

## Heading two with `code` in it

1. First step
2. Second step, long enough to run over more than one line on a phone, so the hanging indent shows
   - nested bullet
   - another, with **bold**
     - third level
3. Third step

   A paragraph inside the item.

   ```sh
   pnpm test --filter tide
   ```

7. Starts again? No: markdown counts on.

- [x] A finished task
- [ ] An open task with `code`
- [ ] Another one

### Heading three

| Harbour | Depth | Status |
| :-- | --: | :-: |
| North pier | 4.2 m | ✅ open |
| South pier with a rather long name | 11.75 m | ⚠️ `survey` |
| Reef | 0.9 m | ❌ **closed** |

| Command | What it does | Default | Since | Notes |
| --- | --- | --- | --- | --- |
| `tide watch --station north --interval 30s` | Follows one station and prints each change | on | 1.4 | Needs a network connection, see [the guide](https://example.com/guide) |
| `tide export` | Writes a CSV | off | 1.6 | |

#### Heading four

> A quote with **bold** in it.
> A second line of it.
>
> - and a list
>
> > A quote in a quote.

> [!NOTE]
> Something the reader should know.

> [!WARNING]
> Something that may go wrong, with `code`.

```ts
export function clamp(value: number, min = 0, max = 100): number {
  // A comment, and a line that is far too long for the width of a phone so that it has to scroll or to wrap.
  if (Number.isNaN(value)) throw new RangeError(`not a number: ${value}`);
  return Math.min(max, Math.max(min, value));
}
```

```diff
--- a/src/tide.ts
+++ b/src/tide.ts
@@ -1,3 +1,4 @@
-export const tide = 1;
+export const tide = 2;
+export const ebb = -tide;
 // unchanged
```

```json
{ "station": "north", "depth": 4.2, "open": true, "notes": null }
```

```
no language here
    indented
```

```mermaid
flowchart LR
  A[Buoy] --> B{Tide?}
  B -->|high| C[Open]
  B -->|low| D[Closed]
```

Inline maths $E = mc^2$ and a block:

$$
\int_0^1 x^2 \, dx = \frac{1}{3}
$$

<details>
<summary>More detail</summary>

Hidden text with a `code` span.

</details>

---

##### Heading five

###### Heading six

A footnote here.[^1] Some HTML: <kbd>Ctrl</kbd>+<kbd>C</kbd>, H<sub>2</sub>O, x<sup>2</sup>. An entity: &amp; &lt;tag&gt; &copy;. Emoji :tada: 🎉 and a colour `#3b82f6`.

![A missing picture](docs/missing.png)

[^1]: The footnote itself.

Last paragraph.
