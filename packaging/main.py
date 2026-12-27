import sys

# Keep imports from changing the signed app's resources.
sys.dont_write_bytecode = True

from bodyreadout.app import main

main()
