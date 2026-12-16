import { TestBed } from '@angular/core/testing';
import { ComplexityFormula } from './complexity-formula';

describe('Complexity formula', () => {
  it('lets a long sum wrap without separating a power from its base or losing the plus sign', () => {
    const fixture = TestBed.createComponent(ComplexityFormula);
    fixture.componentRef.setInput('text', 'n**2 + 1');
    fixture.componentRef.setInput(
      'mathml',
      '<mrow><msup><mi>n</mi><mn>2</mn></msup><mo>+</mo><mn>1</mn></mrow>',
    );
    fixture.detectChanges();
    const terms = fixture.nativeElement.querySelectorAll('math');
    expect(terms).toHaveLength(2);
    expect(terms[0].querySelector('msup mi').textContent).toBe('n');
    expect(terms[1].textContent).toBe('+1');
  });

  it('renders literal property names and falls back to text for invalid or unsafe markup', () => {
    const fixture = TestBed.createComponent(ComplexityFormula);
    const host: HTMLElement = fixture.nativeElement;
    fixture.componentRef.setInput('text', 'x<y');
    fixture.componentRef.setInput('mathml', '<mi>x&lt;y</mi>');
    fixture.detectChanges();
    expect(host.querySelector('math mi')?.textContent).toBe('x<y');

    for (const markup of ['<mi>', '<mi onclick="alert(1)">x</mi>', '<script/>', undefined]) {
      fixture.componentRef.setInput('mathml', markup);
      fixture.detectChanges();
      expect(host.querySelector('math, [onclick], script')).toBeNull();
      expect(host.textContent).toBe('x<y');
    }
  });
});
