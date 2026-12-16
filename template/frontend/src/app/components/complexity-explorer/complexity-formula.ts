import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  effect,
  input,
  viewChild,
} from '@angular/core';

const mathNamespace = 'http://www.w3.org/1998/Math/MathML';
const mathTags = new Set(['mrow', 'mi', 'mo', 'mn', 'msup', 'mfrac']);

/** Accept only the attribute-free presentation elements emitted for Mork's model terms. */
function parseFormula(markup: string): Node | null {
  const xml = new DOMParser().parseFromString(
    `<math xmlns="${mathNamespace}">${markup}</math>`,
    'application/xml',
  );
  const math = xml.documentElement;
  const row = math.firstElementChild;
  if (math.namespaceURI !== mathNamespace || !row) return null;
  for (const node of math.querySelectorAll('*')) {
    if (
      !mathTags.has(node.localName) ||
      node.hasAttributes() ||
      node.namespaceURI !== mathNamespace
    ) {
      return null;
    }
  }
  // Browsers lay out a math element as one box. Let long sums wrap between terms,
  // keeping powers, fractions and the operator with its operand.
  if (row.localName !== 'mrow') return math;
  const children = Array.from(row.children);
  const isPlus = (node: Element) => node.localName === 'mo' && node.textContent === '+';
  if (!children.some(isPlus)) return math;
  const parts = document.createDocumentFragment();
  let term = math.cloneNode(false);
  parts.append(term);
  for (const node of children) {
    if (isPlus(node)) {
      term = math.cloneNode(false);
      parts.append(term);
      node.setAttribute('rspace', '0.22em');
    }
    term.appendChild(node);
  }
  return parts;
}

@Component({
  selector: 'app-complexity-formula',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (rank(); as position) {
      <strong>#{{ position }} →</strong>
    }
    <span #formula [title]="text()"></span>
  `,
  styles: `
    :host {
      display: flex;
      align-items: center;
      gap: 0.6rem;
      min-width: 0;
      line-height: 1.5;
    }
    strong {
      color: var(--mat-sys-primary);
      font: var(--mat-sys-label-large);
      white-space: nowrap;
      min-width: 2.5rem;
    }
    span {
      display: flex;
      align-items: baseline;
      flex-wrap: wrap;
      gap: 0.3em 0.22em;
      overflow-x: auto;
      padding-block: 0.2rem;
    }
    @media (max-width: 30rem) {
      :host {
        gap: 0.4rem;
        align-items: baseline;
      }
      strong {
        min-width: 2rem;
      }
    }
  `,
})
export class ComplexityFormula {
  readonly text = input.required<string>();
  readonly mathml = input<string>();
  readonly rank = input<number>();
  private readonly formula = viewChild.required<ElementRef<HTMLElement>>('formula');

  constructor() {
    effect(() => {
      const markup = this.mathml();
      const math = markup ? parseFormula(markup) : null;
      this.formula().nativeElement.replaceChildren(math ?? this.text());
    });
  }
}
