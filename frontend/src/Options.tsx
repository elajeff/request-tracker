import { label } from "./helpers";

/** The choices of a select whose values are server constants, like IN_PROGRESS. */
export const Options = ({ values }: { values: string[] }) =>
  values.map((value) => (
    <option key={value} value={value}>
      {label(value)}
    </option>
  ));
